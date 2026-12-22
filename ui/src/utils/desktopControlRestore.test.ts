import { describe, expect, it } from "vitest";
import { collectPendingDesktopControlResumes } from "./desktopControlRestore";

describe("collectPendingDesktopControlResumes", () => {
  it("RESUME_PENDING 才补发 resume", () => {
    const items = collectPendingDesktopControlResumes("s1", [
      {
        status: "completed",
        persistenceStatus: "RESUME_PENDING",
        resumeRequestId: "r1",
        controlId: "c1",
      },
    ]);
    expect(items).toHaveLength(1);
    expect(items[0].resumeRequestId).toBe("r1");
  });

  it("RESUMING 只挂观察，不重发", () => {
    expect(
      collectPendingDesktopControlResumes("s1", [
        {
          status: "completed",
          persistenceStatus: "RESUMING",
          resumeRequestId: "r1",
          controlId: "c1",
        },
      ])
    ).toHaveLength(0);
  });

  it("终态 COMPLETED/CANCELLED 不重发", () => {
    expect(
      collectPendingDesktopControlResumes("s1", [
        {
          status: "completed",
          persistenceStatus: "COMPLETED",
          resumeRequestId: "r1",
          controlId: "c1",
        },
        {
          status: "cancelled",
          persistenceStatus: "CANCELLED",
          resumeRequestId: "r2",
          controlId: "c2",
        },
      ])
    ).toHaveLength(0);
  });

  it("pending 待决卡片不补发", () => {
    expect(
      collectPendingDesktopControlResumes("s1", [
        { status: "pending", resumeRequestId: "r1", controlId: "c1" },
      ])
    ).toHaveLength(0);
  });
});
