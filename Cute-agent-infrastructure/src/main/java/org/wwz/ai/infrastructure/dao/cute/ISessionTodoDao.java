package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.SessionTodoPO;

import java.util.List;

@Mapper
public interface ISessionTodoDao {

    List<SessionTodoPO> selectBySessionId(@Param("sessionId") String sessionId);

    /**
     * 唯一键为 {@code (session_id, task_id, deleted)}。同一活动行冲突时更新内容、
     * 保持 {@code deleted = 0} 并刷新 {@code update_time}；已被软删除的行不会被复用。
     */
    int upsert(SessionTodoPO row);

    /**
     * 物理删除该会话的全部 Todo 行。
     *
     * <p>Todo 是会话当前状态而不是历史记录，整表替换必须真正移除旧行：
     * 唯一键是 {@code (session_id, task_id, deleted)}，若沿用软删除，
     * 第二次替换会把 {@code deleted=1} 的行再软删一次并撞上唯一键。</p>
     */
    int deleteAllBySessionId(@Param("sessionId") String sessionId);
}
