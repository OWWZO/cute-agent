package org.wwz.ai.domain.agent.runtime.llm.content;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class ModelContent {

    private final List<ModelContentBlock> blocks;

    private ModelContent(List<ModelContentBlock> blocks) {
        List<ModelContentBlock> normalized = new ArrayList<>();
        if (blocks != null) {
            for (ModelContentBlock block : blocks) {
                if (block != null) {
                    normalized.add(block);
                }
            }
        }
        this.blocks = Collections.unmodifiableList(normalized);
    }

    public static ModelContent text(String text) {
        return new ModelContent(List.of(new TextBlock(StringUtils.defaultString(text))));
    }

    public static ModelContent of(ModelContentBlock... blocks) {
        return new ModelContent(blocks == null ? List.of() : List.of(blocks));
    }

    public static ModelContent of(List<ModelContentBlock> blocks) {
        return new ModelContent(blocks);
    }

    public List<ModelContentBlock> blocks() {
        return blocks;
    }

    public List<ModelContentBlock> getBlocks() {
        return blocks;
    }

    public String text() {
        List<String> parts = new ArrayList<>();
        for (ModelContentBlock block : blocks) {
            if (block instanceof TextBlock textBlock && StringUtils.isNotBlank(textBlock.getText())) {
                parts.add(textBlock.getText());
            }
        }
        return String.join("\n\n", parts);
    }

    public boolean hasMedia() {
        for (ModelContentBlock block : blocks) {
            if (!(block instanceof TextBlock)) {
                return true;
            }
        }
        return false;
    }

    public ModelContent withoutBinary() {
        List<ModelContentBlock> projected = new ArrayList<>(blocks.size());
        for (ModelContentBlock block : blocks) {
            if (block instanceof ImageBlock image) {
                projected.add(new TextBlock("[image omitted: " + StringUtils.defaultIfBlank(image.getMediaType(), "image")
                        + binarySizeSuffix(image.getDataUrl()) + "]"));
            } else if (block instanceof VideoBlock video) {
                projected.add(new TextBlock("[video omitted: " + StringUtils.defaultIfBlank(video.getMediaType(), "video")
                        + binarySizeSuffix(video.getDataUrl()) + "]"));
            } else if (block instanceof FileBlock file) {
                if (StringUtils.isNotBlank(file.getText())) {
                    projected.add(new TextBlock(file.getText()));
                } else if (StringUtils.isNotBlank(file.getUri())) {
                    projected.add(new ResourceLinkBlock(file.getUri(), file.getName(), file.getName()));
                } else {
                    projected.add(new TextBlock("[file omitted: " + StringUtils.defaultIfBlank(file.getMediaType(), "file")
                            + (StringUtils.isBlank(file.getName()) ? "" : ", name=" + file.getName())
                            + binarySizeSuffix(file.getDataUrl()) + "]"));
                }
            } else {
                projected.add(block);
            }
        }
        return new ModelContent(projected);
    }

    public ModelContent withText(String newText) {
        List<ModelContentBlock> projected = new ArrayList<>(blocks.size() + 1);
        boolean placed = false;
        for (ModelContentBlock block : blocks) {
            if (block instanceof TextBlock) {
                if (!placed) {
                    projected.add(new TextBlock(StringUtils.defaultString(newText)));
                    placed = true;
                }
                continue;
            }
            projected.add(block);
        }
        if (!placed) {
            projected.add(0, new TextBlock(StringUtils.defaultString(newText)));
        }
        return new ModelContent(projected);
    }

    public String toJson() {
        return JSON.toJSONString(toJsonList());
    }

    public List<Map<String, Object>> toJsonList() {
        List<Map<String, Object>> result = new ArrayList<>(blocks.size());
        for (ModelContentBlock block : blocks) {
            result.add(toJsonMap(block));
        }
        return result;
    }

    public static ModelContent fromJson(String json) {
        if (StringUtils.isBlank(json)) {
            return new ModelContent(List.of());
        }
        JSONArray array = JSON.parseArray(json);
        if (array == null || array.isEmpty()) {
            return new ModelContent(List.of());
        }
        List<ModelContentBlock> blocks = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            JSONObject object = array.getJSONObject(index);
            ModelContentBlock block = fromJsonObject(object);
            if (block != null) {
                blocks.add(block);
            }
        }
        return new ModelContent(blocks);
    }

    private static Map<String, Object> toJsonMap(ModelContentBlock block) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", block.type());
        if (block instanceof TextBlock text) {
            map.put("text", text.getText());
        } else if (block instanceof ImageBlock image) {
            map.put("mediaType", image.getMediaType());
            map.put("dataUrl", image.getDataUrl());
            if (StringUtils.isNotBlank(image.getDetail())) {
                map.put("detail", image.getDetail());
            }
        } else if (block instanceof FileBlock file) {
            putIfNotNull(map, "mediaType", file.getMediaType());
            putIfNotNull(map, "name", file.getName());
            putIfNotNull(map, "uri", file.getUri());
            putIfNotNull(map, "dataUrl", file.getDataUrl());
            putIfNotNull(map, "text", file.getText());
        } else if (block instanceof VideoBlock video) {
            map.put("mediaType", video.getMediaType());
            map.put("dataUrl", video.getDataUrl());
        } else if (block instanceof ResourceLinkBlock link) {
            map.put("uri", link.getUri());
            putIfNotNull(map, "name", link.getName());
            putIfNotNull(map, "title", link.getTitle());
        }
        return map;
    }

    private static ModelContentBlock fromJsonObject(JSONObject object) {
        if (object == null) {
            return null;
        }
        String type = object.getString("type");
        if (StringUtils.isBlank(type)) {
            return null;
        }
        return switch (type) {
            case "text" -> new TextBlock(object.getString("text"));
            case "image" -> new ImageBlock(
                    object.getString("mediaType"),
                    object.getString("dataUrl"),
                    object.getString("detail"));
            case "file" -> new FileBlock(
                    object.getString("mediaType"),
                    object.getString("name"),
                    object.getString("uri"),
                    object.getString("dataUrl"),
                    object.getString("text"));
            case "video" -> new VideoBlock(object.getString("mediaType"), object.getString("dataUrl"));
            case "resource_link" -> new ResourceLinkBlock(
                    object.getString("uri"),
                    object.getString("name"),
                    object.getString("title"));
            default -> null;
        };
    }

    private static void putIfNotNull(Map<String, Object> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String binarySizeSuffix(String dataUrl) {
        if (StringUtils.isBlank(dataUrl)) {
            return "";
        }
        int comma = dataUrl.indexOf(',');
        int base64Length = comma >= 0 ? dataUrl.length() - comma - 1 : dataUrl.length();
        long bytes = Math.max(0, (base64Length * 3L) / 4L);
        return bytes > 0 ? ", " + bytes + " bytes" : "";
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ModelContent that)) {
            return false;
        }
        return Objects.equals(blocks, that.blocks);
    }

    @Override
    public int hashCode() {
        return Objects.hash(blocks);
    }

    @Override
    public String toString() {
        List<String> types = new ArrayList<>(blocks.size());
        for (ModelContentBlock block : blocks) {
            types.add(block.type());
        }
        return "ModelContent{blocks=" + types + "}";
    }
}
