# -*- coding: utf-8 -*-
"""图表契约强制兜底：软指引被模型忽略时，savefig 前必须扩轴留白并补柱顶标签。

复现背景：工具描述已写明 ylim>=max*1.15 + bar_label，但复验仍出现
轴上限正好等于最大值、柱顶标签被裁切。契约不能只靠模型自觉。
"""
import unittest

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

from cute_tool.tool.chart_quality_guard import (
    enforce_chart_contract,
    install_chart_quality_guard,
)


class ChartQualityGuardTest(unittest.TestCase):
    def tearDown(self):
        plt.close("all")

    def test_ylim_exactly_at_max_is_expanded_and_labels_added(self):
        fig, ax = plt.subplots()
        ax.bar(["A", "B", "C"], [10, 40, 25])
        ax.set_ylim(0, 40)  # 模型手写上限正好等于最大值，柱顶贴轴
        enforce_chart_contract(fig)
        self.assertGreaterEqual(ax.get_ylim()[1], 40 * 1.15)
        texts = [t.get_text() for t in ax.texts]
        self.assertEqual(["10", "40", "25"], texts)

    def test_existing_labels_not_duplicated_but_headroom_still_enforced(self):
        fig, ax = plt.subplots()
        bars = ax.bar(["A", "B"], [5, 20])
        ax.bar_label(bars, padding=3)
        ax.set_ylim(0, 20)
        enforce_chart_contract(fig)
        self.assertGreaterEqual(ax.get_ylim()[1], 20 * 1.15)
        self.assertEqual(2, len(ax.texts))

    def test_adequate_headroom_is_not_shrunk(self):
        fig, ax = plt.subplots()
        ax.bar(["A", "B"], [5, 20])
        ax.set_ylim(0, 100)
        enforce_chart_contract(fig)
        self.assertEqual(100, ax.get_ylim()[1])

    def test_horizontal_bar_expands_xlim_and_labels(self):
        fig, ax = plt.subplots()
        ax.barh(["A", "B"], [30, 12])
        ax.set_xlim(0, 30)
        enforce_chart_contract(fig)
        self.assertGreaterEqual(ax.get_xlim()[1], 30 * 1.15)
        self.assertEqual(["30", "12"], [t.get_text() for t in ax.texts])

    def test_negative_bars_expand_lower_bound(self):
        fig, ax = plt.subplots()
        ax.bar(["A", "B"], [-20, 10])
        ax.set_ylim(-20, 10)
        enforce_chart_contract(fig)
        lo, hi = ax.get_ylim()
        self.assertLessEqual(lo, -20 * 1.15)
        self.assertGreaterEqual(hi, 10 * 1.15)

    def test_non_bar_figure_untouched(self):
        fig, ax = plt.subplots()
        ax.plot([1, 2, 3], [1, 4, 9])
        ax.set_ylim(0, 9)
        enforce_chart_contract(fig)
        self.assertEqual((0, 9), ax.get_ylim())
        self.assertEqual(0, len(ax.texts))

    def test_savefig_path_enforces_contract(self):
        install_chart_quality_guard()
        install_chart_quality_guard()  # 幂等：重复安装不叠加包装
        fig, ax = plt.subplots()
        ax.bar(["A", "B"], [8, 16])
        ax.set_ylim(0, 16)
        import io

        fig.savefig(io.BytesIO(), format="png")
        self.assertGreaterEqual(ax.get_ylim()[1], 16 * 1.15)
        self.assertEqual(["8", "16"], [t.get_text() for t in ax.texts])
        # 二次保存不重复加标签
        fig.savefig(io.BytesIO(), format="png")
        self.assertEqual(2, len(ax.texts))


if __name__ == "__main__":
    unittest.main()
