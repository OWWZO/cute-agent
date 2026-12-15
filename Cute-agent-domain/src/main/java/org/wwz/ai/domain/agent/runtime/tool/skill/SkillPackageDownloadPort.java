package org.wwz.ai.domain.agent.runtime.tool.skill;

import java.io.IOException;

/**
 * 技能包下载端口：领域层只声明下载语义，HTTP 客户端与 IP 钉住实现放在基础设施层。
 */
public interface SkillPackageDownloadPort {

    byte[] download(String url, int maxRedirects, long maxBytes) throws IOException;
}
