import { afterEach, describe, expect, it, vi } from "vitest";
import {
  isBinaryPreviewFileLike,
  isDocxFileLike,
  isLegacyDocFileLike,
  isModel3DFileLike,
  isPdfFileLike,
  isTextCopyableFileLike,
  normalizeTaskFile,
  normalizeToolDisplayFile,
  normalizeSessionArtifactFiles,
  normalizeRelativePath,
  isWordFileLike,
} from "./taskArtifacts";

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("taskArtifacts document type helpers", () => {
  it("detects glb/gltf as 3d models", () => {
    expect(isModel3DFileLike({ name: "bear 3d model.glb", type: "glb" })).toBe(
      true
    );
    expect(
      isModel3DFileLike({ name: "mesh.gltf", type: "", mimeType: "model/gltf+json" })
    ).toBe(true);
    expect(isModel3DFileLike({ name: "a.md", type: "md" })).toBe(false);
    expect(isBinaryPreviewFileLike({ name: "bear 3d model.glb", type: "glb" })).toBe(
      true
    );
  });

  it("detects pdf by extension and mime", () => {
    expect(isPdfFileLike({ name: "a.PDF", type: "pdf" })).toBe(true);
    expect(
      isPdfFileLike({ name: "x", type: "", mimeType: "application/pdf" })
    ).toBe(true);
    expect(isPdfFileLike({ name: "a.md", type: "md" })).toBe(false);
  });

  it("detects docx vs legacy doc", () => {
    expect(isDocxFileLike({ name: "a.docx", type: "docx" })).toBe(true);
    expect(isLegacyDocFileLike({ name: "a.doc", type: "doc" })).toBe(true);
    expect(isLegacyDocFileLike({ name: "a.docx", type: "docx" })).toBe(false);
    expect(isWordFileLike({ name: "a.doc", type: "doc" })).toBe(true);
    expect(isWordFileLike({ name: "a.docx", type: "docx" })).toBe(true);
  });

  it("marks office/binary as non-text-copyable", () => {
    expect(isBinaryPreviewFileLike({ name: "a.pdf", type: "pdf" })).toBe(true);
    expect(isBinaryPreviewFileLike({ name: "a.docx", type: "docx" })).toBe(
      true
    );
    expect(isTextCopyableFileLike({ name: "a.pdf", type: "pdf" })).toBe(false);
    expect(isTextCopyableFileLike({ name: "a.md", type: "md" })).toBe(true);
  });

  it("resolves bare image names through the current file service", () => {
    vi.stubGlobal("window", {
      location: {
        host: "localhost:3000",
        protocol: "http:",
      },
    });

    const file = normalizeTaskFile({
      fileName: "pexels-cat-1931369-fixed.jpg",
      url: "pexels-cat-1931369-fixed.jpg",
      requestId: "session-image-001",
    });

    expect(file?.url).toBe(
      "http://localhost:3000/tool/v1/file_tool/preview/session-image-001/pexels-cat-1931369-fixed.jpg"
    );
    expect(file?.missing).toBe(false);
  });

  it("uses the nested session id for bare files in task results", () => {
    vi.stubGlobal("window", {
      location: {
        host: "localhost:3000",
        protocol: "http:",
      },
    });

    const files = normalizeSessionArtifactFiles(
      [
        {
          displayName: "pexels-cat-1931369-fixed.jpg",
          previewUrl: "pexels-cat-1931369-fixed.jpg",
        },
      ],
      "session-image-002"
    );

    expect(files[0]?.url).toBe(
      "http://localhost:3000/tool/v1/file_tool/preview/session-image-002/pexels-cat-1931369-fixed.jpg"
    );
  });

  it("keeps relativePath when history fileInfo only has basename", () => {
    const files = normalizeSessionArtifactFiles(
      [
        {
          resourceKey: "artifact-style",
          displayName: "style.css",
          relativePath: "site/css/style.css",
          originFileName: "site/css/style.css",
          downloadUrl: "https://file.example.com/site/css/style.css",
          previewUrl: "https://file.example.com/preview/site/css/style.css",
        },
      ],
      "session-1"
    );

    expect(files).toHaveLength(1);
    expect(files[0]?.relativePath).toBe("site/css/style.css");
    expect(files[0]?.name).toBe("style.css");
  });

  it("keeps path normalization stable across repeated calls", () => {
    const raw = "./site\\\\css/./style.css";

    expect(normalizeRelativePath(raw)).toBe("site/css/style.css");
    expect(normalizeRelativePath(raw)).toBe("site/css/style.css");
    expect(normalizeRelativePath("site/css/style.css")).toBe(
      "site/css/style.css"
    );
  });

  it("keeps the display preview URL for artifact cards without a catalog entry", () => {
    const file = normalizeToolDisplayFile({
      name: "cat_test.png",
      path: "tooltest/cat_test.png",
      mime: "image/png",
      size: 2048,
      url: "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
    });

    expect(file).toMatchObject({
      name: "cat_test.png",
      type: "png",
      mimeType: "image/png",
      relativePath: "tooltest/cat_test.png",
      url: "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
    });
    expect(file?.missing).toBe(false);
  });
});
