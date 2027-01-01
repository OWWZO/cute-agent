package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.FileRecordPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * confirm 绑 fileId/record 落点核实（阶段3阻断3）：不信前端 homePath，
 * failed/expired 终态不可再 confirm 转 ready。
 */
public class HomeFileTransferConfirmTest {

    @Test
    public void confirmRejectsReportedPathDifferentFromRecord() {
        FakePort port = new FakePort(record("f1", "attachment",
                "workspace/uploads/f1-note.txt", "pending"));
        FakeHome home = new FakeHome();
        HomeFileTransferApplicationService service = service(port, home);

        Assert.assertThrows(IllegalStateException.class, () ->
                service.confirmUpload("u1", "f1", "workspace/uploads/other.txt", "abc"));
        // 不得拿前端报的路径去 Python 核实，更不得标 ready
        Assert.assertTrue(home.verifyPaths.isEmpty());
        Assert.assertNotEquals("ready", port.findById("f1").getStatus());
    }

    @Test
    public void confirmUsesRecordPathWhenReportedBlank() {
        FakePort port = new FakePort(record("f1", "attachment",
                "workspace/uploads/f1-note.txt", "pending"));
        FakeHome home = new FakeHome();
        Map<String, Object> result = service(port, home)
                .confirmUpload("u1", "f1", null, "abc");
        Assert.assertEquals(List.of("workspace/uploads/f1-note.txt"), home.verifyPaths);
        Assert.assertEquals("ready", result.get("status"));
        Assert.assertEquals("workspace/uploads/f1-note.txt", result.get("homePath"));
    }

    @Test
    public void confirmRejectsSkillPathOutsideSkillsLanding() {
        FakePort port = new FakePort(record("f2", "skill", "", "pending"));
        FakeHome home = new FakeHome();
        HomeFileTransferApplicationService service = service(port, home);

        Assert.assertThrows(IllegalStateException.class, () ->
                service.confirmUpload("u1", "f2", "workspace/uploads/evil/SKILL.md", "abc"));
        Assert.assertTrue(home.verifyPaths.isEmpty());
        Assert.assertNotEquals("ready", port.findById("f2").getStatus());
    }

    @Test
    public void confirmAcceptsSkillLandingUnderSkills() {
        FakePort port = new FakePort(record("f2", "skill", "", "pending"));
        FakeHome home = new FakeHome();
        Map<String, Object> result = service(port, home)
                .confirmUpload("u1", "f2", "skills/demo-skill", "abc");
        Assert.assertEquals(List.of("skills/demo-skill/SKILL.md"), home.verifyPaths);
        Assert.assertEquals("ready", result.get("status"));
        Assert.assertEquals("skills/demo-skill/SKILL.md", result.get("homePath"));
    }

    @Test
    public void confirmRejectsFailedAndExpiredTerminalStates() {
        for (String status : List.of("failed", "expired")) {
            FakePort port = new FakePort(record("f1", "attachment",
                    "workspace/uploads/f1-note.txt", status));
            FakeHome home = new FakeHome();
            HomeFileTransferApplicationService service = service(port, home);
            Assert.assertThrows(IllegalStateException.class, () ->
                    service.confirmUpload("u1", "f1",
                            "workspace/uploads/f1-note.txt", "abc"));
            Assert.assertTrue(home.verifyPaths.isEmpty());
            Assert.assertEquals(status, port.findById("f1").getStatus());
        }
    }

    @Test
    public void confirmReadyIsIdempotentReplay() {
        FakePort port = new FakePort(record("f1", "attachment",
                "workspace/uploads/f1-note.txt", "ready"));
        FakeHome home = new FakeHome();
        Map<String, Object> result = service(port, home)
                .confirmUpload("u1", "f1", "workspace/uploads/f1-note.txt", "abc");
        Assert.assertEquals("ready", result.get("status"));
        Assert.assertTrue(home.verifyPaths.isEmpty());
    }

    private static HomeFileTransferApplicationService service(FakePort port, FakeHome home) {
        return new HomeFileTransferApplicationService(
                port, home, null, "secret", "", "http://py:1601", null);
    }

    private static FileRecordPort.FileRecord record(String id, String purpose,
                                                    String homePath, String status) {
        return FileRecordPort.FileRecord.builder()
                .id(id).ownerId("u1").purpose(purpose).name("note.txt")
                .homePath(homePath).status(status)
                .createdAt(LocalDateTime.now()).build();
    }

    /** 内存 runtime_resources：insert 幂等（同 id 不重复），状态迁移走 CAS 守卫。 */
    static final class FakePort implements FileRecordPort {
        private final Map<String, FileRecord> rows = new LinkedHashMap<>();

        FakePort(FileRecord... initial) {
            for (FileRecord r : initial) {
                rows.put(r.getId(), r);
            }
        }

        @Override
        public boolean insert(FileRecord record) {
            return rows.putIfAbsent(record.getId(), record) == null;
        }

        @Override
        public FileRecord findById(String id) {
            return rows.get(id);
        }

        @Override
        public boolean transitionStatus(String id, String expectedStatus, String status,
                                        String homePath, Long size, String hash,
                                        String metaJson) {
            FileRecord current = rows.get(id);
            if (current == null || !expectedStatus.equals(current.getStatus())) {
                return false;
            }
            rows.put(id, current.toBuilder().status(status)
                    .homePath(homePath == null ? current.getHomePath() : homePath)
                    .size(size == null ? current.getSize() : size)
                    .hash(hash == null ? current.getHash() : hash)
                    .metaJson(metaJson == null ? current.getMetaJson() : metaJson)
                    .build());
            return true;
        }

        @Override
        public List<FileRecord> listPendingBefore(LocalDateTime before, int limit) {
            return rows.values().stream()
                    .filter(r -> "pending".equals(r.getStatus()))
                    .limit(limit).toList();
        }
    }

    static final class FakeHome implements HomeFileClient {
        final List<String> verifyPaths = new ArrayList<>();

        @Override
        public HomeVerify verify(String ownerId, String homePath, String hash) {
            verifyPaths.add(homePath);
            return new HomeVerify(true, true, homePath, 3L, "abc", 1L, 1L, null);
        }

        @Override public HomeStat stat(String o, String p, String c) { throw new UnsupportedOperationException(); }
        @Override public HomeList list(String o, String p, String c, String cur, int l) { throw new UnsupportedOperationException(); }
        @Override public HomeTree tree(String o, String p, String c, Integer d, int e, Long v) { throw new UnsupportedOperationException(); }
        @Override public HomeRead read(String o, String p, String c, ReadOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeWrite write(String o, String p, String c, WriteOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeEdit edit(String o, String p, String c, EditOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeGlob glob(String o, String pat, String p, String c, int m) { throw new UnsupportedOperationException(); }
        @Override public HomeGrep grep(String o, String pat, String p, String c, GrepOptions opt) { throw new UnsupportedOperationException(); }
    }
}
