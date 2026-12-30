import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import GeneralInput, {
  ATTACHMENT_ACCEPT,
  insertComposerNewline,
  MAX_QUERY_CHARS,
  resolveComposerPlaceholder,
  shouldAnimateTextareaHeight,
  shouldHandleComposerEnter,
} from "./index";

describe("GeneralInput", () => {
  it("附件不按扩展名拦截", () => {
    expect(ATTACHMENT_ACCEPT).toBe("");
    expect(MAX_QUERY_CHARS).toBe(8000);
  });

  it("Shift+Enter 不进入发送快捷键分支", () => {
    expect(
      shouldHandleComposerEnter({ key: "Enter", shiftKey: true })
    ).toBe(false);
    expect(
      shouldHandleComposerEnter({ key: "Enter", shiftKey: false })
    ).toBe(true);
  });

  it("Shift+Enter 在光标处插入换行且不压成空格", () => {
    expect(insertComposerNewline("第一行第二行", 3, 3)).toEqual({
      value: "第一行\n第二行",
      caret: 4,
    });
    // 有选区时换行替换选区
    expect(insertComposerNewline("abcdef", 2, 4)).toEqual({
      value: "ab\nef",
      caret: 3,
    });
    // 长度上限内截断，光标不越界
    expect(insertComposerNewline("abcd", 4, 4, 4)).toEqual({
      value: "abcd",
      caret: 4,
    });
  });

  it("上传按钮先打开可见菜单，菜单项再触发可多选文件选择器", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="请输入问题"
        showBtn={false}
        disabled={false}
        size="default"
        send={vi.fn()}
      />
    );

    expect(html).not.toMatch(/<button[^>]*>\s*<button/i);
    expect(html).toMatch(/<input[^>]*multiple[^>]*type="file"/i);
    expect(html).toContain("上传附件，可一次多选");
    expect(html).toContain('aria-haspopup="menu"');
    expect(html).toContain('data-testid="composer-upload-trigger"');
  });

  it("busy 时不展示状态文案", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="任务进行中..."
        showBtn={false}
        disabled
        busy
        size="default"
        send={vi.fn()}
      />
    );

    expect(html).not.toContain("Working");
    expect(html).not.toContain("thinking-shimmer");
  });

  it("恢复当前会话保存的未发送草稿", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-new"
        placeholder="请输入问题"
        showBtn={false}
        disabled={false}
        size="default"
        draftValue="你好"
        send={vi.fn()}
      />
    );

    expect(html).toContain(">你好</textarea>");
  });

  it("输入工具条展示集群模式入口而不是输出格式入口", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="请输入问题"
        showBtn
        disabled={false}
        size="default"
        product={{
          type: "task",
          name: "通用任务",
          placeholder: "请输入问题",
          img: "icon-task",
          color: "text-brand",
        } as CHAT.Product}
        send={vi.fn()}
      />
    );

    expect(html).not.toContain("输出格式");
    expect(html).not.toContain("网页模式");
    expect(html).toContain("集群模式");
  });

  it("欢迎页开启集群模式时不展示本轮计划按钮", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="请输入问题"
        showBtn
        disabled={false}
        size="default"
        collaborationMode="cluster"
        send={vi.fn()}
      />
    );

    expect(html).not.toContain(">计划<");
  });

  it("已有会话（showBtn=false）仍展示集群模式，锁定禁用并提示新建会话切换", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="请输入问题"
        showBtn={false}
        disabled={false}
        size="default"
        collaborationMode="cluster"
        collaborationLocked
        send={vi.fn()}
      />
    );

    expect(html).toContain("集群模式");
    expect(html).toContain("当前会话已绑定协作模式，请新建会话后切换");
    // 禁用原因走 Radix tooltip + aria-label，不再是永不触发的原生 title
    expect(html).toMatch(/<button[^>]*aria-label="集群模式：当前会话已绑定协作模式，请新建会话后切换"[^>]*disabled/);
  });

  it("集群会话展示本轮计划按钮", () => {
    const html = renderToStaticMarkup(
      <GeneralInput
        sessionId="session-1"
        placeholder="请输入问题"
        showBtn={false}
        disabled={false}
        size="default"
        collaborationMode="cluster"
        send={vi.fn()}
      />
    );

    expect(html).toContain("计划");
  });
});


describe("resolveComposerPlaceholder", () => {
  const base = {
    placeholder: "希望 Cute 为你做哪些任务呢？",
    busy: false,
    hasInject: true,
    forcePlanMode: false,
    collaborationMode: "normal",
  };
  it("placeholder 随上下文切换", () => {
    expect(resolveComposerPlaceholder(base)).toBe(base.placeholder);
    expect(resolveComposerPlaceholder({ ...base, busy: true })).toContain("发送指导");
    expect(
      resolveComposerPlaceholder({ ...base, busy: true, hasInject: false })
    ).toContain("等待本轮完成");
    expect(resolveComposerPlaceholder({ ...base, forcePlanMode: true })).toContain("计划");
    expect(
      resolveComposerPlaceholder({ ...base, collaborationMode: "cluster" })
    ).toContain("集群");
  });
});

describe("shouldAnimateTextareaHeight（动效批6）", () => {
  it("单行增减瞬时跟手，大跳变才过渡，reduced 不过渡", () => {
    expect(shouldAnimateTextareaHeight({ previousHeight: 54, nextHeight: 78, reduceMotion: false })).toBe(false);
    expect(shouldAnimateTextareaHeight({ previousHeight: 54, nextHeight: 180, reduceMotion: false })).toBe(true);
    expect(shouldAnimateTextareaHeight({ previousHeight: 180, nextHeight: 54, reduceMotion: false })).toBe(true);
    expect(shouldAnimateTextareaHeight({ previousHeight: 54, nextHeight: 180, reduceMotion: true })).toBe(false);
    expect(shouldAnimateTextareaHeight({ previousHeight: 0, nextHeight: 180, reduceMotion: false })).toBe(false);
  });
});
