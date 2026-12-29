import { beforeEach, describe, expect, it, vi } from "vitest";

const postMock = vi.hoisted(() => vi.fn());
const getMock = vi.hoisted(() => vi.fn());
const fetchMock = vi.hoisted(() => vi.fn());

vi.mock("@/utils/request", () => ({
  default: { post: postMock, get: getMock },
}));
vi.mock("@/lib/deviceId", () => ({ DEVICE_ID: "device-test" }));
vi.mock("@/utils/origin", () => ({
  resolveServiceBaseUrl: () => "https://api.test",
}));
vi.mock("@/stores/auth", () => ({ getAccessToken: () => "token-test" }));

import { uploadFile } from "./homeTransfer";
import { agentFileApi } from "./agentFile";
import { skillAdminApi } from "./skillAdmin";
import { catalogApi } from "./catalog";

const UPLOAD_URL = "https://python.test/v1/home/transfer/upload?ticket=t1";

function jsonResponse(body: unknown, ok = true, status = 200) {
  return {
    ok,
    status,
    text: async () => JSON.stringify(body),
  } as Response;
}

function applyResult(homePath = "workspace/uploads/f1-note.txt") {
  return {
    fileId: "f1",
    homePath,
    uploadUrl: UPLOAD_URL,
    method: "PUT",
    maxBytes: 500 * 1024 * 1024,
  };
}

describe("uploadFile 直连三步", () => {
  beforeEach(() => {
    postMock.mockReset();
    getMock.mockReset();
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  it("attachment 按 apply→PUT 直传→confirm 顺序传参且直传不带鉴权", async () => {
    const order: string[] = [];
    postMock.mockImplementation(async (url: string) => {
      order.push(url);
      return url.endsWith("/apply")
        ? applyResult()
        : {
            fileId: "f1",
            purpose: "attachment",
            sessionId: "s1",
            name: "note.txt",
            homePath: "workspace/uploads/f1-note.txt",
            size: 5,
            hash: "abc",
            status: "ready",
            previewUrl: "https://python.test/preview?ticket=p1",
            downloadUrl: "https://python.test/preview?ticket=p1",
          };
    });
    fetchMock.mockImplementation(async () => {
      order.push("PUT");
      return jsonResponse({
        fileId: "f1",
        purpose: "attachment",
        homePath: "workspace/uploads/f1-note.txt",
        name: "note.txt",
        size: 5,
        hash: "abc",
        mimeType: "text/plain",
      });
    });

    const file = new File(["hello"], "note.txt", { type: "text/plain" });
    const result = await uploadFile(file, "attachment", { sessionId: "s1" });

    expect(order).toEqual([
      "/api/agent/file/transfer/apply",
      "PUT",
      "/api/agent/file/transfer/confirm",
    ]);
    expect(postMock).toHaveBeenNthCalledWith(
      1,
      "/api/agent/file/transfer/apply",
      { purpose: "attachment", name: "note.txt", size: 5, sessionId: "s1" }
    );
    expect(fetchMock).toHaveBeenCalledWith(UPLOAD_URL, {
      method: "PUT",
      body: file,
    });
    expect(postMock).toHaveBeenNthCalledWith(
      2,
      "/api/agent/file/transfer/confirm",
      {
        fileId: "f1",
        homePath: "workspace/uploads/f1-note.txt",
        hash: "abc",
      }
    );
    expect(result.homePath).toBe("workspace/uploads/f1-note.txt");
    expect(result.previewUrl).toContain("ticket=p1");
  });

  it("直传失败抛后端 message 且不 confirm", async () => {
    postMock.mockResolvedValue(applyResult());
    fetchMock.mockResolvedValue(
      jsonResponse({ message: "zip slip detected" }, false, 422)
    );

    const file = new File(["x"], "note.txt");
    await expect(uploadFile(file, "attachment")).rejects.toThrow(
      "zip slip detected"
    );
    expect(postMock).toHaveBeenCalledTimes(1);
  });

  it("confirm 失败抛后端 info", async () => {
    postMock
      .mockResolvedValueOnce(applyResult())
      .mockRejectedValueOnce(new Error("Python Home 中查无此文件，已标 expired"));
    fetchMock.mockResolvedValue(
      jsonResponse({ homePath: "workspace/uploads/f1-note.txt", hash: "abc" })
    );

    const file = new File(["hello"], "note.txt");
    await expect(uploadFile(file, "attachment")).rejects.toThrow(
      "Python Home 中查无此文件"
    );
  });

  it("apply 失败不直传", async () => {
    postMock.mockRejectedValue(new Error("单文件上传上限 500MB"));
    const file = new File(["hello"], "note.txt");
    await expect(uploadFile(file, "attachment")).rejects.toThrow("500MB");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("skill-parse 直传即预览、不 confirm", async () => {
    postMock.mockResolvedValue(applyResult(""));
    fetchMock.mockResolvedValue(
      jsonResponse({
        fileId: "f1",
        purpose: "skill-parse",
        name: "demo-skill",
        description: "演示技能",
        files: ["SKILL.md", "scripts/run.py"],
        fileCount: 2,
      })
    );

    const file = new File(["zip"], "demo.zip");
    const result = await uploadFile(file, "skill-parse");

    expect(postMock).toHaveBeenCalledTimes(1);
    expect(result.direct.name).toBe("demo-skill");
    expect(result.confirm).toBeUndefined();
  });
});

describe("旧入口映射兼容", () => {
  beforeEach(() => {
    postMock.mockReset();
    getMock.mockReset();
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  it("uploadConversationFile 映射 relativePath/previewUrl/type", async () => {
    postMock
      .mockResolvedValueOnce(applyResult("workspace/uploads/f1-report.PDF"))
      .mockResolvedValueOnce({
        fileId: "f1",
        purpose: "attachment",
        name: "report.PDF",
        homePath: "workspace/uploads/f1-report.PDF",
        size: 3,
        hash: "abc",
        status: "ready",
        previewUrl: "https://python.test/preview?ticket=p1",
        downloadUrl: "https://python.test/preview?ticket=p1",
      });
    fetchMock.mockResolvedValue(
      jsonResponse({
        homePath: "workspace/uploads/f1-report.PDF",
        hash: "abc",
        mimeType: "application/pdf",
      })
    );

    const uploaded = await agentFileApi.uploadConversationFile(
      "s1",
      new File(["pdf"], "report.PDF", { type: "application/pdf" })
    );

    expect(uploaded).toMatchObject({
      name: "report.PDF",
      type: "pdf",
      size: 3,
      relativePath: "workspace/uploads/f1-report.PDF",
      resourceKey: "workspace/uploads/f1-report.PDF",
      previewUrl: "https://python.test/preview?ticket=p1",
      url: "https://python.test/preview?ticket=p1",
      originFileName: "report.PDF",
    });
  });

  it("skillAdmin parsePackage/upload 映射预览与 SkillRow", async () => {
    postMock.mockResolvedValue(applyResult(""));
    getMock.mockResolvedValue([{ name: "demo-skill" }]);
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        name: "demo-skill",
        description: "演示技能",
        files: ["SKILL.md"],
        fileCount: 1,
      })
    );

    const preview = await skillAdminApi.parsePackage(
      new File(["zip"], "demo.zip")
    );
    expect(preview).toEqual({
      name: "demo-skill",
      description: "演示技能",
      extraFiles: ["SKILL.md"],
      nameTaken: true,
    });

    postMock.mockReset();
    postMock
      .mockResolvedValueOnce(applyResult(""))
      .mockResolvedValueOnce({
        fileId: "f1",
        purpose: "skill",
        name: "demo.zip",
        homePath: "skills/demo-skill/SKILL.md",
        size: 3,
        hash: "abc",
        status: "ready",
      });
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        skillName: "demo-skill",
        homePath: "skills/demo-skill",
        hash: "abc",
      })
    );

    const row = await skillAdminApi.upload(new File(["zip"], "demo.zip"), true);
    expect(row).toEqual({
      name: "demo-skill",
      description: null,
      basePath: "skills/demo-skill/SKILL.md",
    });
    // confirm 回传直传给的 skills/<name>，后端补 /SKILL.md 核实
    expect(postMock).toHaveBeenLastCalledWith(
      "/api/agent/file/transfer/confirm",
      { fileId: "f1", homePath: "skills/demo-skill", hash: "abc" }
    );
  });

  it("catalog parseSkillPackage/uploadSkill 同走直连", async () => {
    postMock.mockResolvedValue(applyResult(""));
    getMock.mockResolvedValue({ skills: [], mcps: [] });
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ name: "demo-skill", description: null, files: ["SKILL.md"] })
    );

    const preview = await catalogApi.parseSkillPackage(
      new File(["zip"], "demo.zip")
    );
    expect(preview.nameTaken).toBe(false);

    postMock.mockReset();
    postMock
      .mockResolvedValueOnce(applyResult(""))
      .mockResolvedValueOnce({
        fileId: "f1",
        purpose: "skill",
        name: "demo.zip",
        homePath: "skills/demo-skill/SKILL.md",
        status: "ready",
      });
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        skillName: "demo-skill",
        homePath: "skills/demo-skill",
        hash: "abc",
      })
    );

    const record = await catalogApi.uploadSkill(new File(["zip"], "demo.zip"));
    expect(record.name).toBe("demo-skill");
  });
});
