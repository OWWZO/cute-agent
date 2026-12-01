import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { MarkdownMediaError } from "./MarkdownMedia";

describe("MarkdownMedia — 播放失败提示", () => {
  it("按媒体类型给出可理解的文案", () => {
    const videoHtml = renderToStaticMarkup(
      <MarkdownMediaError kind="video" src="/preview/s1/clip.mp4" />
    );
    const audioHtml = renderToStaticMarkup(
      <MarkdownMediaError kind="audio" src="/preview/s1/voice.mp3" />
    );

    expect(videoHtml).toContain("无法播放该视频");
    expect(audioHtml).toContain("无法播放该音频");
  });

  it("错误态提供打开/下载入口", () => {
    const html = renderToStaticMarkup(
      <MarkdownMediaError
        kind="video"
        src="https://files.example/preview/s1/clip.mp4"
      />
    );

    expect(html).toContain("无法播放该视频");
    expect(html).toContain(
      'href="https://files.example/preview/s1/clip.mp4"'
    );
    expect(html).toContain("打开文件");
  });
});
