import { describe, expect, it } from "vitest";

import { COMPOSER_UPLOAD_MENU_CLASS_NAME } from "./ComposerFooter";

describe("上传菜单重叠回归", () => {
  it("菜单宽不绑 32px 触发器，文案一行放得下", () => {
    // DropdownMenuContent 默认 w-(--radix-dropdown-menu-trigger-width)
    // + min-w-32：触发器 32px 时菜单只有 128px，
    // 「上传附件，可一次多选」被挤成多行与提示项重叠。
    expect(COMPOSER_UPLOAD_MENU_CLASS_NAME).toContain("w-56");
    expect(COMPOSER_UPLOAD_MENU_CLASS_NAME).toContain("min-w-56");
  });
});
