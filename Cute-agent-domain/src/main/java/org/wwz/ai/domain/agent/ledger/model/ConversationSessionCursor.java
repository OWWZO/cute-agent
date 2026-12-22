package org.wwz.ai.domain.agent.ledger.model;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * Keyset cursor for the recent-session ordering.
 * <p>字段不可变，只能通过 {@link #from}、{@link #validated}、{@link #decode} 构造，
 * 保证不变量（{@code id > 0}）在对象生命周期内始终成立。</p>
 */
@Getter
@EqualsAndHashCode
@ToString
public class ConversationSessionCursor {

    private static final int VERSION = 2;
    private static final int LEGACY_VERSION = 1;
    private static final String INVALID_MESSAGE = "非法会话 cursor";

    private final LocalDateTime lastActiveAt;

    /** 置顶段游标：非空表示上一页末行在置顶段，续查先走完置顶段再进普通段。 */
    private final LocalDateTime pinnedAt;

    private final Long id;

    private ConversationSessionCursor(LocalDateTime lastActiveAt, LocalDateTime pinnedAt, Long id) {
        this.lastActiveAt = lastActiveAt;
        this.pinnedAt = pinnedAt;
        this.id = id;
    }

    public static ConversationSessionCursor from(DialogueSessionView session) {
        if (session == null) {
            throw new IllegalArgumentException("session cursor source cannot be null");
        }
        return validated(session.getLastActiveAt(), session.getPinnedAt(), session.getId());
    }

    public static ConversationSessionCursor validated(LocalDateTime lastActiveAt, Long id) {
        return validated(lastActiveAt, null, id);
    }

    public static ConversationSessionCursor validated(LocalDateTime lastActiveAt,
                                                      LocalDateTime pinnedAt,
                                                      Long id) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException("session cursor fields are invalid");
        }
        return new ConversationSessionCursor(lastActiveAt, pinnedAt, id);
    }

    public String encode() {
        ConversationSessionCursor cursor = validated(lastActiveAt, pinnedAt, id);
        return KeysetCursorCodec.encode(VERSION, output -> {
            output.writeBoolean(cursor.lastActiveAt != null);
            if (cursor.lastActiveAt != null) {
                output.writeUTF(cursor.lastActiveAt.toString());
            }
            output.writeBoolean(cursor.pinnedAt != null);
            if (cursor.pinnedAt != null) {
                output.writeUTF(cursor.pinnedAt.toString());
            }
            output.writeLong(cursor.id);
        });
    }

    public static ConversationSessionCursor decode(String encoded) {
        try {
            return KeysetCursorCodec.decode(encoded, VERSION, INVALID_MESSAGE, input -> {
                LocalDateTime lastActiveAt = input.readBoolean()
                        ? LocalDateTime.parse(input.readUTF())
                        : null;
                LocalDateTime pinnedAt = input.readBoolean()
                        ? LocalDateTime.parse(input.readUTF())
                        : null;
                long id = input.readLong();
                return validated(lastActiveAt, pinnedAt, id);
            });
        } catch (IllegalArgumentException v2Failure) {
            // 部署前已打开的旧标签页手里是 v1 cursor：按普通段续查，不让分页直接报错。
            return KeysetCursorCodec.decode(encoded, LEGACY_VERSION, INVALID_MESSAGE, input -> {
                LocalDateTime lastActiveAt = input.readBoolean()
                        ? LocalDateTime.parse(input.readUTF())
                        : null;
                long id = input.readLong();
                return validated(lastActiveAt, null, id);
            });
        }
    }

}
