package org.wwz.ai.domain.agent.runtime.cuteui;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析模型返回的 SEARCH/REPLACE 块；只解析，不执行模型代码。
 */
public final class CuteUiSearchReplaceParser {

    private static final String SEARCH = "<<<<<<< SEARCH";
    private static final String SEPARATOR = "=======";
    private static final String REPLACE = ">>>>>>> REPLACE";
    private static final int MAX_BLOCKS = 3;

    private CuteUiSearchReplaceParser() {
    }

    public static List<CuteUiRepairBlock> parse(String output) {
        if (output == null || output.isBlank()) {
            return List.of();
        }
        String[] lines = output.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<CuteUiRepairBlock> blocks = new ArrayList<>();
        int i = 0;
        while (i < lines.length && blocks.size() < MAX_BLOCKS) {
            if (!SEARCH.equals(lines[i].trim())) {
                i++;
                continue;
            }
            List<String> search = new ArrayList<>();
            i++;
            while (i < lines.length && !SEPARATOR.equals(lines[i].trim())) {
                search.add(lines[i++]);
            }
            if (i >= lines.length) {
                break;
            }
            i++;
            List<String> replace = new ArrayList<>();
            while (i < lines.length && !REPLACE.equals(lines[i].trim())) {
                replace.add(lines[i++]);
            }
            if (i >= lines.length) {
                break;
            }
            i++;
            String searchText = String.join("\n", search);
            if (!searchText.isBlank()) {
                blocks.add(new CuteUiRepairBlock(searchText, String.join("\n", replace)));
            }
        }
        return blocks;
    }
}
