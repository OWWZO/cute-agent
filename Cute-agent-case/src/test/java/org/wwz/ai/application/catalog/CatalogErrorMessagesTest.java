package org.wwz.ai.application.catalog;

import org.junit.Assert;
import org.junit.Test;

public class CatalogErrorMessagesTest {

    @Test
    public void duplicateKeyMapsToHumanMessage() {
        String message = CatalogErrorMessages.userFacing("创建模型配置",
                new RuntimeException("Duplicate entry 'model-1' for key 'uk_model_id'"));

        Assert.assertEquals(
                "创建模型配置失败：已存在相同标识的配置，请换一个 ID 或直接编辑已有配置",
                message);
    }

    @Test
    public void missingColumnMapsToMigrationHint() {
        String message = CatalogErrorMessages.userFacing("更新模型配置",
                new RuntimeException("### Error updating database.  Cause: "
                        + "java.sql.SQLSyntaxErrorException: Unknown column 'supports_image' in 'field list'"));

        Assert.assertTrue(message.contains("数据库结构与当前版本不一致"));
        Assert.assertTrue(message.contains("迁移"));
        Assert.assertFalse(message.contains("supports_image"));
    }

    @Test
    public void connectionFailureMapsToHumanMessage() {
        String message = CatalogErrorMessages.userFacing("查询模型配置列表",
                new RuntimeException("Communications link failure"));

        Assert.assertTrue(message.contains("连不上数据库"));
    }

    @Test
    public void plainRootCauseIsPassedThroughWithAction() {
        String message = CatalogErrorMessages.userFacing("创建 API 配置",
                new IllegalStateException("模型目录刷新失败：上游返回 503"));

        Assert.assertEquals("创建 API 配置失败：模型目录刷新失败：上游返回 503", message);
    }

    @Test
    public void sqlAndCredentialsAreStripped() {
        String message = CatalogErrorMessages.userFacing("更新 API 配置",
                new RuntimeException("update failed api_key=sk-live-secret-value-123456 "
                        + "### SQL: UPDATE runtime_providers SET api_key = 'sk-live-secret-value-123456'"));

        Assert.assertFalse(message.contains("sk-live-secret-value-123456"));
        Assert.assertFalse(message.contains("UPDATE runtime_providers"));
        Assert.assertFalse(message.contains("未知失败"));
    }

    @Test
    public void bearerAndUrlUserinfoAreMasked() {
        String message = CatalogErrorMessages.userFacing("创建模型配置",
                new RuntimeException("call https://user:pass123@example.com/v1 failed, "
                        + "Authorization: Bearer abc.def.ghi"));

        Assert.assertFalse(message.contains("pass123"));
        Assert.assertFalse(message.contains("abc.def.ghi"));
    }

    @Test
    public void blankMessageFallsBackToLogHintNotUnknownFailure() {
        String message = CatalogErrorMessages.userFacing("删除模型配置",
                new RuntimeException());

        Assert.assertEquals("删除模型配置失败，请查看后端日志定位原因", message);
    }
}
