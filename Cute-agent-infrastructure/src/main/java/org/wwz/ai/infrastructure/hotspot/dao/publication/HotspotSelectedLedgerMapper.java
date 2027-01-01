package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface HotspotSelectedLedgerMapper extends BaseMapper<HotspotSelectedLedgerPO> {

    @Select("SELECT COALESCE(MAX(seq), 0) + 1 FROM feed_selection_events FOR UPDATE")
    long nextSeq();
}
