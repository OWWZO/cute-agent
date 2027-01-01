package org.wwz.ai.infrastructure.dao.po;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * Persistence object for identity_sessions（spec 034 第 6 批）。
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class UserAuthSessionPO {

    private String sessionId;

    private String userId;

    @ToString.Exclude
    private String refreshTokenHash;

    private String deviceId;

    private String deviceName;

    @ToString.Exclude
    private String ip;

    @ToString.Exclude
    private String userAgent;

    private LocalDateTime expiresAt;

    private LocalDateTime lastSeenAt;

    private LocalDateTime revokedAt;

    private LocalDateTime createdAt;
}
