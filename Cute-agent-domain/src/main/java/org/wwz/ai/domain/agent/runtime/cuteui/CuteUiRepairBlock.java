package org.wwz.ai.domain.agent.runtime.cuteui;

/**
 * 一处最小 JS 源码替换。
 */
public record CuteUiRepairBlock(String searchText, String replaceText) {
    public CuteUiRepairBlock {
        searchText = searchText == null ? "" : searchText;
        replaceText = replaceText == null ? "" : replaceText;
    }
}
