package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.FileRecordPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRegistry;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 阶段3阻断10：Skill 关页面对账可 ready。
 * 申请落预期 homePath + 已装快照；对账按 skill 名核实 Python 已安装，
 * 标 ready 并刷新注册表，不再等 1 小时标 expired。
 */
public class HomeFileTransferSkillReconcileTest {

    static final class MemRecords implements FileRecordPort {
        final Map<String, FileRecord> map = new LinkedHashMap<>();
        public boolean insert(FileRecord r) {
            return map.putIfAbsent(r.getId(), r) == null;
        }
        public FileRecord findById(String id) { return map.get(id); }
        public boolean transitionStatus(String id, String expectedStatus, String status,
                                        String homePath, Long size,
                                        String hash, String metaJson) {
            FileRecord r = map.get(id);
            if (r == null || !expectedStatus.equals(r.getStatus())) {
                return false;
            }
            map.put(id, r.toBuilder().status(status)
                    .homePath(homePath == null ? r.getHomePath() : homePath)
                    .size(size == null ? r.getSize() : size)
                    .hash(hash == null ? r.getHash() : hash)
                    .metaJson(metaJson == null ? r.getMetaJson() : metaJson).build());
            return true;
        }
        public List<FileRecord> listPendingBefore(LocalDateTime before, int limit) {
            List<FileRecord> out = new ArrayList<>();
            for (FileRecord r : map.values()) {
                if ("pending".equals(r.getStatus())
                        && (r.getCreatedAt() == null || r.getCreatedAt().isBefore(before))) {
                    out.add(r);
                }
            }
            return out;
        }
    }

    static final class FakeHome implements HomeFileClient {
        final List<Map<String, Object>> skills = new ArrayList<>();
        public List<Map<String, Object>> listSkills(String ownerId) { return skills; }
        public HomeVerify verify(String ownerId, String homePath, String hash) {
            boolean exists = skills.stream().anyMatch(
                    s -> homePath.equals(s.get("homePath")));
            return new HomeVerify(exists, exists, homePath, exists ? 42L : null,
                    exists ? "abc123" : null, exists ? 7L : null, 1L,
                    Map.of("skillName", "demo-skill"));
        }
        public Map<String, Object> cleanupStaging(String ownerId) { return Map.of(); }
        public HomeStat stat(String o, String p, String c) { throw new UnsupportedOperationException(); }
        public HomeList list(String o, String p, String c, String cur, int l) { throw new UnsupportedOperationException(); }
        public HomeTree tree(String o, String p, String c, Integer d, int e, Long k) { throw new UnsupportedOperationException(); }
        public HomeRead read(String o, String p, String c, ReadOptions opt) { throw new UnsupportedOperationException(); }
        public HomeWrite write(String o, String p, String c, WriteOptions opt) { throw new UnsupportedOperationException(); }
        public HomeEdit edit(String o, String p, String c, EditOptions opt) { throw new UnsupportedOperationException(); }
        public HomeGlob glob(String o, String pat, String p, String c, int m) { throw new UnsupportedOperationException(); }
        public HomeGrep grep(String o, String pat, String p, String c, GrepOptions opt) { throw new UnsupportedOperationException(); }
    }

    private HomeFileTransferApplicationService service(MemRecords records, FakeHome home,
                                                       AtomicInteger refreshes) {
        SkillRegistry registry = org.mockito.Mockito.mock(SkillRegistry.class);
        org.mockito.Mockito.doAnswer(inv -> { refreshes.incrementAndGet(); return null; })
                .when(registry).refresh();
        return new HomeFileTransferApplicationService(records, home, null,
                "secret", "", "", null,
                new org.springframework.beans.factory.ObjectProvider<SkillRegistry>() {
                    public SkillRegistry getObject() { return registry; }
                    public SkillRegistry getObject(Object... args) { return registry; }
                    public SkillRegistry getIfAvailable() { return registry; }
                    public SkillRegistry getIfUnique() { return registry; }
                });
    }

    @Test
    public void applySkillRecordsExpectedHomePath() {
        MemRecords records = new MemRecords();
        FakeHome home = new FakeHome();
        var svc = service(records, home, new AtomicInteger());
        Map<String, Object> applied = svc.applyUpload("user1", "skill", "demo-skill.zip",
                100L, "sess-1");
        Assert.assertEquals("skills/demo-skill/SKILL.md", applied.get("homePath"));
        FileRecordPort.FileRecord record = records.findById(String.valueOf(applied.get("fileId")));
        Assert.assertEquals("skills/demo-skill/SKILL.md", record.getHomePath());
    }

    @Test
    public void reconcileMarksInstalledSkillReadyAndRefreshesRegistry() {
        MemRecords records = new MemRecords();
        FakeHome home = new FakeHome();
        AtomicInteger refreshes = new AtomicInteger();
        var svc = service(records, home, refreshes);
        Map<String, Object> applied = svc.applyUpload("user1", "skill", "demo-skill.zip",
                100L, "sess-1");
        String fileId = String.valueOf(applied.get("fileId"));
        // 关页面：直传已装进 Python，但没调 confirm；把创建时间拨旧过对账窗。
        FileRecordPort.FileRecord r = records.findById(fileId);
        records.map.put(fileId, r.toBuilder()
                .createdAt(LocalDateTime.now().minusMinutes(30)).build());
        home.skills.add(Map.of("name", "demo-skill", "source", "home",
                "homePath", "skills/demo-skill/SKILL.md"));

        svc.reconcilePending();

        Assert.assertEquals("ready", records.findById(fileId).getStatus());
        Assert.assertEquals("skills/demo-skill/SKILL.md",
                records.findById(fileId).getHomePath());
        Assert.assertTrue("注册表应刷新", refreshes.get() >= 1);
    }

    @Test
    public void reconcileDoesNotReadyPreExistingSkillWithoutInstall() {
        MemRecords records = new MemRecords();
        FakeHome home = new FakeHome();
        home.skills.add(Map.of("name", "demo-skill", "source", "home",
                "homePath", "skills/demo-skill/SKILL.md"));
        var svc = service(records, home, new AtomicInteger());
        Map<String, Object> applied = svc.applyUpload("user1", "skill", "demo-skill.zip",
                100L, "sess-1");
        String fileId = String.valueOf(applied.get("fileId"));
        FileRecordPort.FileRecord r = records.findById(fileId);
        records.map.put(fileId, r.toBuilder()
                .createdAt(LocalDateTime.now().minusMinutes(30)).build());

        svc.reconcilePending();

        Assert.assertEquals("pending", records.findById(fileId).getStatus());
    }
}
