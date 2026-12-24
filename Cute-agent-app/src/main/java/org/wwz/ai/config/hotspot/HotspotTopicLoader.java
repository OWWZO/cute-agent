package org.wwz.ai.config.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 读取公开站点主题目录与站点文案；配置变更无需改 Java 代码。
 */
@Component
public class HotspotTopicLoader {

    private final HotspotTopicCatalog catalog;
    private final HotspotSiteContent siteContent;

    public HotspotTopicLoader() {
        this.catalog = loadCatalog();
        this.siteContent = loadSiteContent();
    }

    public HotspotTopicCatalog catalog() {
        return catalog;
    }

    public HotspotSiteContent siteContent() {
        return siteContent;
    }

    private static HotspotTopicCatalog loadCatalog() {
        JSONObject root = readJson("hotspot/topics.json");
        List<HotspotTopicCatalog.Group> groups = new ArrayList<>();
        JSONArray rawGroups = root.getJSONArray("groups");
        if (rawGroups != null) {
            for (Object raw : rawGroups) {
                JSONObject row = (JSONObject) raw;
                groups.add(HotspotTopicCatalog.Group.builder()
                        .key(row.getString("key"))
                        .name(row.getString("name"))
                        .blurb(row.getString("blurb"))
                        .build());
            }
        }
        List<HotspotTopicCatalog.Topic> topics = new ArrayList<>();
        JSONArray rawTopics = root.getJSONArray("topics");
        if (rawTopics != null) {
            for (Object raw : rawTopics) {
                JSONObject row = (JSONObject) raw;
                topics.add(HotspotTopicCatalog.Topic.builder()
                        .slug(row.getString("slug"))
                        .name(row.getString("name"))
                        .group(row.getString("group"))
                        .definition(row.getString("definition"))
                        .entityId(row.getString("entityId"))
                        .aliases(strings(row.getJSONArray("aliases")))
                        .tags(strings(row.getJSONArray("tags")))
                        .build());
            }
        }
        return new HotspotTopicCatalog(groups, topics);
    }

    private static HotspotSiteContent loadSiteContent() {
        JSONObject root = readJson("hotspot/site/changelog.json");
        List<HotspotSiteContent.ChangelogRelease> releases = new ArrayList<>();
        JSONArray rawReleases = root.getJSONArray("releases");
        if (rawReleases != null) {
            for (Object raw : rawReleases) {
                JSONObject row = (JSONObject) raw;
                releases.add(HotspotSiteContent.ChangelogRelease.builder()
                        .id(row.getString("id"))
                        .date(row.getString("date"))
                        .time(row.getString("time"))
                        .kind(row.getString("kind"))
                        .title(row.getString("title"))
                        .body(strings(row.getJSONArray("body")))
                        .urgent(row.getBooleanValue("urgent"))
                        .build());
            }
        }
        return HotspotSiteContent.builder()
                .changelogVersion(root.getString("latestVersion"))
                .releases(List.copyOf(releases))
                .build();
    }

    private static List<String> strings(JSONArray array) {
        if (array == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : array) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return List.copyOf(out);
    }

    private static JSONObject readJson(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream input = resource.getInputStream()) {
            return JSON.parseObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("failed to read hotspot resource: " + path, e);
        }
    }
}
