import { describe, expect, it } from "vitest";

import {
  findFirstFreeSlotRange,
  formatAssetPlaceholder,
  insertAssetPlaceholders,
  parseAssetPlaceholders,
  removeAssetPlaceholders,
  resolveAssetPlaceholderDeletion,
  resolveAssetKind,
  validateAssetBindings,
} from "./assetTokens";

describe("assetTokens", () => {
  it("会在光标位置插入图片和文件占位符", () => {
    const result = insertAssetPlaceholders(
      "先看这个，再看后面",
      4,
      4,
      1,
      ["image", "file"]
    );

    expect(result.text).toBe("先看这个[Image #1] [File #2]，再看后面");
    expect(result.caret).toBe("先看这个[Image #1] [File #2]".length);
  });

  it("解析占位符并保留位置和类型", () => {
    expect(parseAssetPlaceholders("a [Image #1] b [File #2]")).toEqual([
      {
        kind: "image",
        slot: 1,
        raw: "[Image #1]",
        start: 2,
        end: 12,
      },
      {
        kind: "file",
        slot: 2,
        raw: "[File #2]",
        start: 15,
        end: 24,
      },
    ]);
  });

  it("多文件分配连续且不与已有编号冲突的 slot", () => {
    expect(findFirstFreeSlotRange(new Set([1, 3]), 2)).toBe(4);
    expect(findFirstFreeSlotRange(new Set([1, 2]), 1)).toBe(3);
    expect(findFirstFreeSlotRange(new Set(), 3)).toBe(1);
  });

  it("删除附件时同步移除正文中同编号占位符", () => {
    expect(removeAssetPlaceholders("看 [Image #1] 和 [Image #2]", 1)).toBe(
      "看  和 [Image #2]"
    );
  });

  it("退格在占位符末尾或内部时整块删除", () => {
    const text = "你好[Image #1]";
    expect(resolveAssetPlaceholderDeletion(text, text.length, text.length, "Backspace")).toEqual({
      start: 2,
      end: 12,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 5, 5, "Backspace")).toEqual({
      start: 2,
      end: 12,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 2, 2, "Backspace")).toBeNull();
  });

  it("Delete 在占位符开头或内部时整块删除，在末尾时不拦截", () => {
    const text = "a [File #2] b";
    expect(resolveAssetPlaceholderDeletion(text, 2, 2, "Delete")).toEqual({
      start: 2,
      end: 11,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 6, 6, "Delete")).toEqual({
      start: 2,
      end: 11,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 11, 11, "Delete")).toBeNull();
  });

  it("选区部分覆盖占位符时扩展到整个占位符，多个占位符一并删除", () => {
    const text = "看 [Image #1] 和 [File #2] 完";
    expect(resolveAssetPlaceholderDeletion(text, 5, 8, "Backspace")).toEqual({
      start: 2,
      end: 12,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 5, 20, "Backspace")).toEqual({
      start: 2,
      end: 24,
      caret: 2,
    });
    expect(resolveAssetPlaceholderDeletion(text, 0, 2, "Backspace")).toBeNull();
  });

  it("只删除光标紧邻的那个占位符", () => {
    const text = "看 [Image #1] 和 [Image #2]";
    expect(resolveAssetPlaceholderDeletion(text, text.length, text.length, "Backspace")).toEqual({
      start: 15,
      end: 25,
      caret: 15,
    });
  });

  it("按 MIME 或扩展名识别图片附件", () => {
    expect(resolveAssetKind({ name: "home.png", type: "" })).toBe("image");
    expect(resolveAssetKind({ name: "dialog.bin", type: "image/png" })).toBe(
      "image"
    );
    expect(resolveAssetKind({ name: "report.pdf", type: "application/pdf" })).toBe(
      "file"
    );
  });

  it("上传完成且路径合法时允许发送", () => {
    const validation = validateAssetBindings(
      `首页 ${formatAssetPlaceholder(1, "image")} 改一下`,
      [
        {
          id: "att-1",
          slot: 1,
          kind: "image",
          status: "success",
          relativePath: "attachments/a/home.png",
        },
      ]
    );

    expect(validation.valid).toBe(true);
    expect(validation.activeSlots.has(1)).toBe(true);
  });

  it("上传中、缺路径、重复或引用不存在附件时拒绝发送", () => {
    expect(
      validateAssetBindings("[Image #1]", [
        { id: "a", slot: 1, kind: "image", status: "uploading" },
      ]).issues[0]?.code
    ).toBe("uploading");
    expect(
      validateAssetBindings("[Image #1]", [
        {
          id: "a",
          slot: 1,
          kind: "image",
          status: "success",
          relativePath: "../escape.png",
        },
      ]).issues[0]?.code
    ).toBe("invalid_path");
    expect(
      validateAssetBindings("[Image #1] [Image #1]", [
        {
          id: "a",
          slot: 1,
          kind: "image",
          status: "success",
          relativePath: "attachments/a/home.png",
        },
      ]).issues[0]?.code
    ).toBe("duplicate");
    expect(validateAssetBindings("[Image #2]", []).issues[0]?.code).toBe(
      "missing"
    );
  });

  it("正文未引用的附件标记为 unused，不进入发送集合", () => {
    const validation = validateAssetBindings("只看文字", [
      {
        id: "att-1",
        slot: 1,
        kind: "image",
        status: "success",
        relativePath: "attachments/a/home.png",
      },
    ]);

    expect(validation.unusedIds).toEqual(["att-1"]);
    expect(validation.activeSlots.size).toBe(0);
  });

  it("占位符类型和附件类型不一致时拒绝发送", () => {
    expect(
      validateAssetBindings("[Image #1]", [
        {
          id: "att-1",
          slot: 1,
          kind: "file",
          status: "success",
          relativePath: "attachments/a/report.pdf",
        },
      ]).issues[0]?.code
    ).toBe("kind_mismatch");
  });
});
