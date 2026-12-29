package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.FileRecordPO;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface IFileRecordDao {

    int insert(FileRecordPO row);

    FileRecordPO selectById(@Param("id") String id);

    int transitionStatus(@Param("id") String id,
                         @Param("expectedStatus") String expectedStatus,
                         @Param("status") String status,
                     @Param("homePath") String homePath, @Param("size") Long size,
                     @Param("hash") String hash, @Param("metaJson") String metaJson);

    List<FileRecordPO> selectPendingBefore(@Param("before") LocalDateTime before,
                                           @Param("limit") int limit);
}
