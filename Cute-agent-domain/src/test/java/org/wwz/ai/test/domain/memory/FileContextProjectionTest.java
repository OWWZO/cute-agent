package org.wwz.ai.test.domain.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryProjector;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

/**
 * 附件清单必须按 file_context 分类持久化，并在下一轮 hydrate 时恢复 model-only 语义。
 */
public class FileContextProjectionTest {

    @Test
    public void projectsAndHydratesFileContextKind() {
        WorkingMemoryProjector projector = new WorkingMemoryProjector();
        Message fileContext = Message.modelOnlyUserMessage(
                "<system-reminder>附件清单</system-reminder>",
                Message.MODEL_ONLY_KIND_FILE_CONTEXT);

        List<WorkingMemoryMessage> rows = projector.project(
                List.of(fileContext), "s1", "r1", 1L);

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("MODEL_ONLY", rows.get(0).getVisibility());
        Assert.assertEquals(Message.MODEL_ONLY_KIND_FILE_CONTEXT, rows.get(0).getMessageKind());

        List<Message> hydrated = projector.hydrate(rows);
        Assert.assertEquals(1, hydrated.size());
        Assert.assertTrue(Boolean.TRUE.equals(hydrated.get(0).getModelOnly()));
        Assert.assertEquals(Message.MODEL_ONLY_KIND_FILE_CONTEXT,
                hydrated.get(0).getModelOnlyKind());
    }

    @Test
    public void legacyModelOnlyMessageFallsBackToBackgroundKind() {
        WorkingMemoryProjector projector = new WorkingMemoryProjector();
        Message legacy = Message.builder()
                .role(RoleType.USER)
                .modelOnly(true)
                .content("<task-notification>done</task-notification>")
                .build();

        List<WorkingMemoryMessage> rows = projector.project(
                List.of(legacy), "s1", "r1", 1L);

        Assert.assertEquals(Message.MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION,
                rows.get(0).getMessageKind());
        Assert.assertEquals(Message.MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION,
                projector.hydrate(rows).get(0).getModelOnlyKind());
    }
}
