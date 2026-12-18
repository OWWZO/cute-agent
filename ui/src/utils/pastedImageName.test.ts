import { describe, expect, it } from "vitest";

import { resolvePastedImageFileName } from "./pastedImageName";

describe("resolvePastedImageFileName", () => {
  it("renames generic pasted image names with the slot", () => {
    const file = new File(["x"], "image.png", { type: "image/png" });

    const renamed = resolvePastedImageFileName(file, 3);

    expect(renamed.name).toBe("粘贴图片-3.png");
    expect(renamed.type).toBe("image/png");
  });

  it("keeps meaningful file names untouched", () => {
    const file = new File(["x"], "home.png", { type: "image/png" });

    expect(resolvePastedImageFileName(file, 1)).toBe(file);
  });

  it("keeps blob names for non-image files", () => {
    const file = new File(["x"], "blob", { type: "application/pdf" });

    expect(resolvePastedImageFileName(file, 1)).toBe(file);
  });

  it("infers extension from mime when the name has none", () => {
    const file = new File(["x"], "image", { type: "image/webp" });

    expect(resolvePastedImageFileName(file, 2).name).toBe("粘贴图片-2.webp");
  });
});
