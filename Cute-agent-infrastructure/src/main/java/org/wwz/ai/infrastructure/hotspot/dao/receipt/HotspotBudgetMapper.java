package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;

/** 热点预算落在 feed_budgets（budget_key=service，owner 为空为系统）。 */
@Mapper
public interface HotspotBudgetMapper extends BaseMapper<HotspotBudgetPO> {

    /**
     * 一条语句同时完成“补默认预算行”和“取排他行锁”。
     * 不能用 INSERT IGNORE + SELECT ... FOR UPDATE 两步：重复键分支先拿共享锁，
     * 再升级排他锁时并发事务会互相等待成环（真实 MySQL 8.4 已复现）。
     */
    @Insert("INSERT INTO feed_budgets (budget_id, owner_user_id, budget_key, limit_amount, period_key, "
            + "service, per_minute, per_hour, per_day, note, updated_at) "
            + "VALUES (UUID(), NULL, #{service}, #{perDay}, 'hotspot', "
            + "#{service}, #{perMinute}, #{perHour}, #{perDay}, #{note}, UTC_TIMESTAMP(3)) "
            + "ON DUPLICATE KEY UPDATE per_minute = per_minute")
    int lockRow(HotspotBudgetPO budget);
}
