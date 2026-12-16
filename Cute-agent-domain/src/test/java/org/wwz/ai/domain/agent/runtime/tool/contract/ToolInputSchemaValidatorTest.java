package org.wwz.ai.domain.agent.runtime.tool.contract;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 入参校验器与别名归一化：结构问题必须拦住，可转换的类型（数字/布尔字符串）必须放行。
 */
public class ToolInputSchemaValidatorTest {

    private static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "path", Map.of("type", "string"),
                    "line_count", Map.of("type", "integer"),
                    "mode", Map.of("type", "string", "enum", List.of("text", "image")),
                    "nested", Map.of(
                            "type", "object",
                            "properties", Map.of("flag", Map.of("type", "boolean")),
                            "required", List.of("flag"))),
            "required", List.of("path"));

    @Test
    public void missingRequiredFieldIsRejected() {
        ToolInputSchemaValidator.Result result =
                ToolInputSchemaValidator.validateStructure(SCHEMA, Map.of("line_count", 10));

        Assert.assertFalse(result.valid());
        Assert.assertEquals("$.path", result.field());
        Assert.assertTrue(result.error().contains("missing required field 'path'"));
    }

    @Test
    public void wrongTypeIsRejected() {
        ToolInputSchemaValidator.Result result = ToolInputSchemaValidator.validateStructure(
                SCHEMA, Map.of("path", "a.txt", "line_count", "many"));

        Assert.assertFalse(result.valid());
        Assert.assertEquals("$.line_count", result.field());
    }

    @Test
    public void enumViolationIsRejected() {
        ToolInputSchemaValidator.Result result = ToolInputSchemaValidator.validateStructure(
                SCHEMA, Map.of("path", "a.txt", "mode", "video"));

        Assert.assertFalse(result.valid());
        Assert.assertEquals("$.mode", result.field());
    }

    @Test
    public void nestedObjectRequiredFieldIsChecked() {
        ToolInputSchemaValidator.Result result = ToolInputSchemaValidator.validateStructure(
                SCHEMA, Map.of("path", "a.txt", "nested", Map.of()));

        Assert.assertFalse(result.valid());
        Assert.assertEquals("$.nested.flag", result.field());
    }

    @Test
    public void numericAndBooleanTextAreAccepted() {
        ToolInputSchemaValidator.Result result = ToolInputSchemaValidator.validateStructure(
                SCHEMA, Map.of("path", "a.txt", "line_count", "20",
                        "nested", Map.of("flag", "true")));

        Assert.assertTrue(result.error(), result.valid());
    }

    @Test
    public void optionalNullFieldIsTreatedAsAbsent() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", "a.txt");
        args.put("line_count", null);

        Assert.assertTrue(ToolInputSchemaValidator.validateStructure(SCHEMA, args).valid());
    }

    @Test
    public void valueBoundsAreOnlyEnforcedInFullValidation() {
        Map<String, Object> bounded = Map.of(
                "type", "object",
                "properties", Map.of("limit", Map.of("type", "integer", "minimum", 1, "maximum", 10)),
                "required", List.of("limit"));
        Map<String, Object> args = Map.of("limit", 99);

        Assert.assertTrue("结构校验不应拦截越界值，工具自己会 clamp",
                ToolInputSchemaValidator.validateStructure(bounded, args).valid());
        Assert.assertFalse(ToolInputSchemaValidator.validate(bounded, args).valid());
    }

    @Test
    public void aliasesFillMissingCurrentNameButNeverOverwriteIt() {
        Map<String, String> aliases = Map.of(
                "offset", "start_line",
                "file_path", "path");

        Map<String, Object> fromLegacy = ToolArgumentNormalizer.normalize(
                Map.of("file_path", "a.txt", "offset", 5), aliases);
        Assert.assertEquals("a.txt", fromLegacy.get("path"));
        Assert.assertEquals(5, fromLegacy.get("start_line"));

        Map<String, Object> bothPresent = ToolArgumentNormalizer.normalize(
                Map.of("path", "new.txt", "file_path", "old.txt"), aliases);
        Assert.assertEquals("显式当前参数必须优先", "new.txt", bothPresent.get("path"));
    }

    @Test
    public void aliasesNeverMutateIncomingArgs() {
        Map<String, Object> original = new LinkedHashMap<>();
        original.put("file_path", "a.txt");

        ToolArgumentNormalizer.normalize(original, Map.of("file_path", "path"));

        Assert.assertEquals(1, original.size());
        Assert.assertFalse(original.containsKey("path"));
    }
}
