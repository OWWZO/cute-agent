export interface OpenUiDisplay {
  text: string;
  streaming: boolean;
  frozen: boolean;
}

export interface SourceRepair {
  source: string;
  program: string;
}

/** 修复只对它对应的源码有效；文本一换就当帧失效，不能等 effect 再清。 */
export function selectRepairForSource(
  source: string,
  repair: SourceRepair | null
): string | null {
  return repair?.source === source ? repair.program : null;
}

/**
 * 决定程序块当前该交给渲染器的是什么。
 *
 * 流式阶段必须继续把当前程序交给 Renderer：前向引用和未闭合语句在流式解析里是正常
 * 状态，提前拦截会让所有界面都先闪成“正在准备”。只有最终校验失败时，才保留最后一帧
 * 已渲染程序，等待修复结果通过验收后再切换。
 */
export function resolveOpenUiDisplay({
  program,
  repaired,
  streaming,
  invalid,
  lastRendered,
  hasRoot = false
}: {
  program: string;
  repaired: string | null;
  streaming: boolean;
  invalid: boolean;
  lastRendered: string | null;
  /**
   * 终态程序虽然校验失败，但 parser 仍产出了 root。root 存在说明 Renderer
   * 已经能画出这棵树，此时继续按流式模式渲染当前程序，比整块换成"正在准备界面"
   * 更接近用户刚才看到的内容。
   */
  hasRoot?: boolean;
}): OpenUiDisplay | null {
  if (!invalid) {
    return {
      text: repaired ?? program,
      streaming,
      frozen: false
    };
  }
  const fallback = lastRendered?.trim()
    ? lastRendered
    : hasRoot
      ? repaired ?? program
      : null;
  if (!fallback?.trim()) {
    return null;
  }
  return {
    text: fallback,
    streaming: true,
    frozen: true
  };
}
