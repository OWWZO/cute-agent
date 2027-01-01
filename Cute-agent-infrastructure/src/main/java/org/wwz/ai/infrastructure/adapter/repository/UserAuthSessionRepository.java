package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.auth.entity.UserAuthSession;
import org.wwz.ai.domain.auth.repository.IUserAuthSessionRepository;
import org.wwz.ai.infrastructure.dao.IUserAuthSessionDao;
import org.wwz.ai.infrastructure.dao.po.UserAuthSessionPO;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;

/**
 * MyBatis adapter for refresh-session persistence.
 */
@Repository
@RequiredArgsConstructor
public class UserAuthSessionRepository implements IUserAuthSessionRepository {

    private final IUserAuthSessionDao userAuthSessionDao;

    @Override
    public UserAuthSession findBySessionId(String sessionId) {
        UserAuthSessionPO session = userAuthSessionDao.queryBySessionId(sessionId);
        return session == null ? null : toDomain(session);
    }

    @Override
    public UserAuthSession findByRefreshTokenHash(String refreshTokenHash) {
        UserAuthSessionPO session = userAuthSessionDao.queryByRefreshTokenHash(refreshTokenHash);
        return session == null ? null : toDomain(session);
    }

    @Override
    public UserAuthSession save(UserAuthSession session) {
        UserAuthSessionPO po = toPO(session);
        // spec 034 第 6 批：设备节点与客户端上下文同步 device_nodes/device_client_contexts。
        String deviceKey = deviceKey(session);
        String deviceId = UUID.nameUUIDFromBytes(
                (session.getUserId() + "|" + deviceKey).getBytes(StandardCharsets.UTF_8)).toString();
        po.setDeviceId(deviceId);
        LocalDateTime now = session.getCreatedAt() == null ? LocalDateTime.now() : session.getCreatedAt();
        try {
            userAuthSessionDao.upsertDeviceNode(deviceId, session.getUserId(), deviceKey,
                    session.getDeviceName(), now);
            userAuthSessionDao.upsertClientContext(session.getUserId(), deviceId,
                    session.getDeviceName(), session.getIp(), session.getUserAgent(), now);
        } catch (RuntimeException ignored) {
            // 设备登记失败不阻断登录会话创建。
            po.setDeviceId(null);
        }
        userAuthSessionDao.insert(po);
        recordEvent(session.getUserId(), po.getDeviceId(), "identity_session_created", now);
        return session;
    }

    private static String deviceKey(UserAuthSession session) {
        String raw = (session.getDeviceName() == null ? "" : session.getDeviceName())
                + "|" + (session.getUserAgent() == null ? "" : session.getUserAgent());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    /** 登录/吊销/设备事件进 runtime_events；失败不阻断主流程。 */
    private void recordEvent(String userId, String deviceId, String eventName, LocalDateTime now) {
        try {
            userAuthSessionDao.insertIdentityEvent(userId, deviceId, eventName, now);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public boolean rotate(String sessionId,
                          String currentRefreshTokenHash,
                          String nextRefreshTokenHash,
                          LocalDateTime lastSeenAt,
                          LocalDateTime expiresAt) {
        return userAuthSessionDao.rotate(
                sessionId,
                currentRefreshTokenHash,
                nextRefreshTokenHash,
                lastSeenAt,
                expiresAt) > 0;
    }

    @Override
    public boolean revokeByRefreshTokenHash(String refreshTokenHash, LocalDateTime revokedAt) {
        UserAuthSessionPO existing = userAuthSessionDao.queryByRefreshTokenHash(refreshTokenHash);
        boolean revoked = userAuthSessionDao.revokeByRefreshTokenHash(refreshTokenHash, revokedAt) > 0;
        if (revoked && existing != null) {
            recordEvent(existing.getUserId(), existing.getDeviceId(),
                    "identity_session_revoked", revokedAt);
        }
        return revoked;
    }

    @Override
    public int revokeByUserId(String userId, LocalDateTime revokedAt) {
        int revoked = userAuthSessionDao.revokeByUserId(userId, revokedAt);
        if (revoked > 0) {
            recordEvent(userId, null, "identity_sessions_revoked", revokedAt);
        }
        return revoked;
    }

    @Override
    public int revokeByUserIdExcept(String userId, String retainedSessionId, LocalDateTime revokedAt) {
        int revoked = userAuthSessionDao.revokeByUserIdExcept(userId, retainedSessionId, revokedAt);
        if (revoked > 0) {
            recordEvent(userId, null, "identity_sessions_revoked", revokedAt);
        }
        return revoked;
    }

    private UserAuthSession toDomain(UserAuthSessionPO po) {
        return UserAuthSession.builder()
                .sessionId(po.getSessionId())
                .userId(po.getUserId())
                .refreshTokenHash(po.getRefreshTokenHash())
                .deviceName(po.getDeviceName())
                .ip(po.getIp())
                .userAgent(po.getUserAgent())
                .expiresAt(po.getExpiresAt())
                .lastSeenAt(po.getLastSeenAt())
                .revokedAt(po.getRevokedAt())
                .createdAt(po.getCreatedAt())
                .build();
    }

    private UserAuthSessionPO toPO(UserAuthSession session) {
        return UserAuthSessionPO.builder()
                .sessionId(session.getSessionId())
                .userId(session.getUserId())
                .refreshTokenHash(session.getRefreshTokenHash())
                .deviceName(session.getDeviceName())
                .ip(session.getIp())
                .userAgent(session.getUserAgent())
                .expiresAt(session.getExpiresAt())
                .lastSeenAt(session.getLastSeenAt())
                .revokedAt(session.getRevokedAt())
                .createdAt(session.getCreatedAt())
                .build();
    }
}
