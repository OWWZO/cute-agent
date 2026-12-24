package org.wwz.ai.domain.hotspot.operations.port;

import java.nio.file.Path;

/**
 * 数据库逻辑备份适配器。
 */
public interface HotspotBackupDumper {

    void dump(Path target, String jdbcUrl, String username, String password) throws Exception;
}
