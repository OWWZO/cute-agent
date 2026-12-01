# -*- coding: utf-8 -*-
import sys
import unittest
from pathlib import Path

import pandas as pd

from cute_tool.tool.analysis_component.analysis_ops import analyze, transform_data
from cute_tool.tool.analysis_component.data_model import DataModel, Measure
from cute_tool.tool.analysis_component.data_model import SiblingGroupContainer

_SKILL_SCRIPTS = (
    Path(__file__).resolve().parents[2]
    / "runtime"
    / "skills"
    / "data-analysis"
    / "scripts"
)
_COMPONENT_SCRIPTS = (
    Path(__file__).resolve().parents[1]
    / "cute_tool"
    / "tool"
    / "analysis_component"
)

_SKILL_ONLY_IMPORTS = {
    "from cute_data_model import": "from cute_tool.tool.analysis_component.data_model import",
    "from cute_insights import": "from cute_tool.tool.analysis_component.insights import",
}


class AnalysisOpsTest(unittest.TestCase):
    def test_transform_rate(self):
        df = pd.DataFrame(
            {"channel": ["a", "a", "b"], "amount": [10, 10, 20]}
        )

        result = transform_data(df, "channel", "amount", "quantity", "rate")

        self.assertEqual(["a", "b"], result["channel"].tolist())
        self.assertAlmostEqual(0.5, result["Rate(amount)"].iloc[0])
        self.assertAlmostEqual(0.5, result["Rate(amount)"].iloc[1])

    def test_transform_rejects_unknown_measure_type(self):
        df = pd.DataFrame({"channel": ["a", "b"], "amount": [1, 2]})

        with self.assertRaises(ValueError) as ctx:
            transform_data(df, "channel", "amount", "amount", "rate")

        self.assertIn("measure_type", str(ctx.exception))

    def test_analyze_outstanding_last(self):
        df = pd.DataFrame(
            {
                "region": [f"region-{i}" for i in range(8)],
                "profit": [10.0, 8.0, 6.0, 5.0, 4.0, 3.0, 2.0, -20.0],
            }
        )

        result = analyze(df, "region", "profit", "quantity", "OutstandingLast")

        self.assertEqual("OutstandingLast", result["type"])

    def test_analyze_trend_parses_year_month(self):
        df = pd.DataFrame(
            {
                "month": [f"2025-{month:02d}" for month in range(1, 9)],
                "amount": [10, 12, 14, 13, 18, 20, 19, 25],
            }
        )

        result = analyze(df, "month", "amount", "quantity", "Trend")

        self.assertIn("type", result)

    def test_analyze_reports_missing_column(self):
        df = pd.DataFrame({"channel": ["a", "b"], "amount": [1, 2]})

        with self.assertRaises(ValueError) as ctx:
            analyze(df, "missing", "amount", "quantity", "OutstandingFirst")

        self.assertIn("missing", str(ctx.exception))
        self.assertIn("channel", str(ctx.exception))

    def test_analyze_rejects_nan_measure(self):
        df = pd.DataFrame({"channel": ["a", "b"], "amount": [1.0, float("nan")]})

        with self.assertRaises(ValueError) as ctx:
            analyze(df, "channel", "amount", "quantity", "Attribution")

        self.assertIn("NaN", str(ctx.exception))


class DataAnalysisSkillTest(unittest.TestCase):
    def test_legacy_typo_alias_still_works(self):
        df = pd.DataFrame({"channel": ["a", "a", "b"], "amount": [1, 2, 3]})
        data_model = DataModel(
            data=df,
            measure=Measure(name="amount", column="amount", agg="sum", type="quantity"),
        )

        groups = SiblingGroupContainer.constract_from_data_model(data_model=data_model)

        self.assertTrue(groups)

    def test_skill_scripts_match_component_source(self):
        for name in ("data_model", "insights", "analysis_ops"):
            with self.subTest(name=name):
                component = (_COMPONENT_SCRIPTS / f"{name}.py").read_text(
                    encoding="utf-8"
                )
                skill = (_SKILL_SCRIPTS / f"cute_{name}.py").read_text(
                    encoding="utf-8"
                )
                for short, full in _SKILL_ONLY_IMPORTS.items():
                    skill = skill.replace(short, full)

                self.assertEqual(
                    component.replace("\r\n", "\n").strip(),
                    skill.replace("\r\n", "\n").strip(),
                )

    def test_skill_scripts_are_importable(self):
        sys.path.insert(0, str(_SKILL_SCRIPTS))
        try:
            from cute_analysis import insight
        finally:
            sys.path.remove(str(_SKILL_SCRIPTS))

        df = pd.DataFrame({"channel": ["a", "b", "c"], "amount": [3, 2, 1]})
        self.assertIsInstance(
            insight(df, "channel", "amount", "quantity", "OutstandingFirst"),
            dict,
        )

    def test_skill_md_documents_fixed_import(self):
        text = (_SKILL_SCRIPTS.parent / "SKILL.md").read_text(encoding="utf-8")

        self.assertIn("skills/data-analysis/scripts", text)
        self.assertIn("from cute_analysis import insight", text)


if __name__ == "__main__":
    unittest.main()
