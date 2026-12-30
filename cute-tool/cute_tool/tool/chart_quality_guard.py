# -*- coding: utf-8 -*-
"""图表质量契约的强制兜底：savefig 前扩数值轴留白并补柱顶标签。

背景：code_execution 工具描述已写明「数值轴上限至少最大值 1.15 倍、
柱顶 bar_label」，但复验仍出现轴上限正好等于最大值、标签被裁切——
软指引靠模型自觉不可靠，且 exec_command 跑 Python、workspaceFile
旧脚本等路径根本看不到那段指引。契约改在保存这一必经点上强制：
只要图里有柱状容器，保存前就把数值轴扩到至少 1.15 倍极值，
且图上没有任何文本标注时自动补柱顶数值标签。

只扩不缩、不动非柱状图、不重复加标签；守卫自身异常不阻断保存。
"""
from __future__ import annotations

import math
from typing import Any

_HEADROOM = 1.15
# 柱子太多时逐柱标签只会糊成一片（如直方图式密集柱），只保留白不补标签。
_MAX_LABELED_BARS = 30
_INSTALLED = False


def install_chart_quality_guard() -> None:
    """幂等安装：patch Figure.savefig（plt.savefig 最终也走它）。"""
    global _INSTALLED
    if _INSTALLED:
        return
    try:
        from matplotlib.figure import Figure
    except Exception:
        return
    original = Figure.savefig
    if getattr(original, "__chart_guard_patched__", False):
        _INSTALLED = True
        return

    def guarded(self, *args, **kwargs):
        try:
            enforce_chart_contract(self)
        except Exception:
            # 兜底失败不能把用户本来能保存的图弄丢；契约逻辑由单测钉死。
            pass
        return original(self, *args, **kwargs)

    guarded.__chart_guard_patched__ = True
    guarded.__name__ = "savefig"
    Figure.savefig = guarded
    _INSTALLED = True


def enforce_chart_contract(figure: Any) -> None:
    """对 figure 中每个含柱状容器的 axes 扩轴留白并按需补标签。"""
    from matplotlib.container import BarContainer

    for ax in figure.axes:
        containers = [c for c in ax.containers if isinstance(c, BarContainer)]
        if not containers:
            continue
        for container in containers:
            _expand_numeric_axis(ax, container)
        _add_missing_bar_labels(ax, containers)


def _expand_numeric_axis(ax: Any, container: Any) -> None:
    horizontal = getattr(container, "orientation", None) == "horizontal"
    if horizontal:
        if ax.get_xscale() == "log":
            return
        lo, hi = ax.get_xlim()
        ends = [
            end
            for patch in container.patches
            for end in (patch.get_x(), patch.get_x() + patch.get_width())
        ]
        new_lo, new_hi = _expanded_limits(lo, hi, ends)
        if (new_lo, new_hi) != (lo, hi):
            ax.set_xlim(new_lo, new_hi)
    else:
        if ax.get_yscale() == "log":
            return
        lo, hi = ax.get_ylim()
        ends = [
            end
            for patch in container.patches
            for end in (patch.get_y(), patch.get_y() + patch.get_height())
        ]
        new_lo, new_hi = _expanded_limits(lo, hi, ends)
        if (new_lo, new_hi) != (lo, hi):
            ax.set_ylim(new_lo, new_hi)


def _expanded_limits(lo: float, hi: float, ends: list[float]) -> tuple[float, float]:
    finite = [float(v) for v in ends if v is not None and math.isfinite(float(v))]
    if not finite or lo > hi:
        # 无有效柱端点，或作者故意反转坐标轴：不动。
        return lo, hi
    top = max(finite)
    bottom = min(finite)
    if top > 0:
        hi = max(hi, top * _HEADROOM)
    if bottom < 0:
        lo = min(lo, bottom * _HEADROOM)
    return lo, hi


def _add_missing_bar_labels(ax: Any, containers: list[Any]) -> None:
    # 图上已有任何文本标注（bar_label / annotate / text）就视为作者已处理，
    # 不再叠加，避免双份标签重叠；留白已由 _expand_numeric_axis 保证不裁切。
    if len(ax.texts) > 0:
        return
    total = sum(len(c.patches) for c in containers)
    if total == 0 or total > _MAX_LABELED_BARS:
        return
    for container in containers:
        labels = [f"{float(v):g}" for v in container.datavalues]
        ax.bar_label(container, labels=labels, padding=3)
