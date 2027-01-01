package org.wwz.ai.test.domain;

import org.junit.Test;
import org.wwz.ai.application.agent.widget.RuntimeWidgetApplicationService;
import org.wwz.ai.domain.agent.widget.IRuntimeWidgetRepository;
import org.wwz.ai.domain.agent.widget.RuntimeWidget;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * spec 034 第 5 批：widget 状态新建、CAS 更新、冲突与 owner 隔离。
 */
public class RuntimeWidgetApplicationServiceTest {

    private static class FakeRepository implements IRuntimeWidgetRepository {
        private final Map<String, RuntimeWidget> store = new HashMap<>();

        private static String key(String owner, String session, String widget) {
            return owner + "\n" + session + "\n" + widget;
        }

        @Override
        public List<RuntimeWidget> listBySession(String ownerUserId, String sessionId) {
            return store.values().stream()
                    .filter(w -> w.getOwnerUserId().equals(ownerUserId)
                            && w.getSessionId().equals(sessionId))
                    .toList();
        }

        @Override
        public RuntimeWidget find(String ownerUserId, String sessionId, String widgetId) {
            return store.get(key(ownerUserId, sessionId, widgetId));
        }

        @Override
        public int insert(RuntimeWidget widget) {
            store.put(key(widget.getOwnerUserId(), widget.getSessionId(),
                    widget.getWidgetId()), widget);
            return 1;
        }

        @Override
        public int updateStateCas(String ownerUserId, String sessionId, String widgetId,
                                  String dataJson, String stateJson, int expectedVersion) {
            RuntimeWidget widget = find(ownerUserId, sessionId, widgetId);
            if (widget == null || widget.getStateVersion() != expectedVersion) {
                return 0;
            }
            if (dataJson != null) {
                widget.setDataJson(dataJson);
            }
            if (stateJson != null) {
                widget.setStateJson(stateJson);
            }
            widget.setStateVersion(expectedVersion + 1);
            return 1;
        }
    }

    @Test
    public void createThenCasUpdate() {
        RuntimeWidgetApplicationService service =
                new RuntimeWidgetApplicationService(new FakeRepository());

        RuntimeWidget created = service.upsert("u1", "s1", "w1", null, "chart",
                "{\"a\":1}", "{\"open\":true}", 0);
        assertEquals(Integer.valueOf(1), created.getStateVersion());

        RuntimeWidget updated = service.upsert("u1", "s1", "w1", null, null,
                null, "{\"open\":false}", 1);
        assertEquals(Integer.valueOf(2), updated.getStateVersion());
        assertEquals("{\"open\":false}", updated.getStateJson());
    }

    @Test
    public void staleVersionConflicts() {
        RuntimeWidgetApplicationService service =
                new RuntimeWidgetApplicationService(new FakeRepository());
        service.upsert("u1", "s1", "w1", null, "chart", null, "{}", 0);
        service.upsert("u1", "s1", "w1", null, null, null, "{}", 1);

        assertThrows(RuntimeWidgetApplicationService.WidgetVersionConflictException.class,
                () -> service.upsert("u1", "s1", "w1", null, null, null, "{}", 1));
        assertThrows(RuntimeWidgetApplicationService.WidgetVersionConflictException.class,
                () -> service.upsert("u1", "s1", "w1", null, "chart", null, "{}", 0));
    }

    @Test
    public void ownerIsolation() {
        RuntimeWidgetApplicationService service =
                new RuntimeWidgetApplicationService(new FakeRepository());
        service.upsert("u1", "s1", "w1", null, "chart", null, "{}", 0);

        assertTrue(service.list("u2", "s1").isEmpty());
        assertEquals(1, service.list("u1", "s1").size());
    }
}
