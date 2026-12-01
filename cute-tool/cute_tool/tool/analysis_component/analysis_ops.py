# -*- coding: utf-8 -*-
"""自动分析与沙箱 skill 共用的纯函数。

``transform_data`` / ``analyze`` 只依赖 pandas、scipy 与本地 data_model/insights，
不依赖 smolagents、cute_tool 运行时和日志上下文，因此可以原样放进 E2B 沙箱。
"""

from __future__ import annotations

from typing import Any

import pandas as pd
from pandas.api.types import is_numeric_dtype

from cute_tool.tool.analysis_component.data_model import (
    DataModel,
    Measure,
    SiblingGroup,
)
from cute_tool.tool.analysis_component.insights import (
    InsightFactoryDict,
    InsightType,
)


def _measure_agg(measure_type: str) -> str:
    return "sum" if measure_type == "quantity" else "max"


def transform_data(
    df: pd.DataFrame,
    column: str,
    measure: str,
    measure_type: str,
    trans_type: str,
) -> pd.DataFrame:
    """按单一变换类型生成占比/排名/增长/与均值差。"""
    if measure_type not in {"quantity", "ratio"}:
        raise ValueError(
            f"measure_type 只支持 quantity 或 ratio，收到 {measure_type!r}"
        )
    if trans_type not in {"rate", "rank", "increase", "sub_avg"}:
        raise ValueError(
            f"trans_type 只支持 rate / rank / increase / sub_avg，收到 {trans_type!r}"
        )
    agg = _measure_agg(measure_type)
    if trans_type == "rate":
        df = df.groupby(column).agg({measure: agg}).reset_index()
        df[f"Rate({measure})"] = df[measure] / df[measure].sum()
    if trans_type == "increase":
        df = (
            df.groupby(column)
            .agg({measure: agg})
            .sort_values(by=column, ascending=True)
            .reset_index()
        )
        df[f"Increase({measure})"] = df[measure].diff(1)
        df = df.dropna()
    if trans_type == "sub_avg":
        df = df.groupby(column).agg({measure: agg}).reset_index()
        avg = df[measure].sum() / df[measure].size
        df[f"{measure}-avg"] = df[measure] - avg
    if trans_type == "rank":
        df = df.groupby(column).agg({measure: agg}).reset_index()
        df[f"Rank({measure})"] = (
            df[measure].rank(ascending=False, method="dense").astype(int)
        )
    return df


def analyze(
    df: pd.DataFrame,
    breakdown: str,
    measure: str,
    measure_type: str,
    analysis_method: str,
) -> Any:
    """执行一种统计洞察；输入错误时给出可读的 ValueError。"""
    _validate_input(df, breakdown, measure, measure_type, analysis_method)
    if analysis_method in {"Trend", "ChangePoint"}:
        df = df.copy()
        df[breakdown] = _to_datetime(df[breakdown], breakdown)

    data_model = DataModel(
        data=df,
        measure=Measure(
            name=measure,
            column=measure,
            agg=_measure_agg(measure_type),
            type=measure_type,
        ),
    )
    breakdown_cols = [c for c in data_model.columns if c.name == breakdown]
    if not breakdown_cols:
        raise ValueError(
            f"breakdown 列 {breakdown!r} 在数据中只有一个取值，无法用于分组分析"
        )
    sibling_group = SiblingGroup(data=data_model, breakdown=breakdown_cols[0])
    insight: InsightType = InsightFactoryDict[analysis_method].from_data(
        sibling_group
    )
    return (
        insight.model_dump(exclude={"data"})
        if insight
        else {"description": "无分析结论"}
    )


def _validate_input(
    df: pd.DataFrame,
    breakdown: str,
    measure: str,
    measure_type: str,
    analysis_method: str,
) -> None:
    if not isinstance(df, pd.DataFrame) or df.empty:
        raise ValueError("df 必须是非空 pandas.DataFrame")
    if breakdown not in df.columns:
        raise ValueError(
            f"breakdown 列 {breakdown!r} 不存在；现有列：{list(df.columns)}"
        )
    if measure not in df.columns:
        raise ValueError(
            f"measure 列 {measure!r} 不存在；现有列：{list(df.columns)}"
        )
    if breakdown == measure:
        raise ValueError("breakdown 与 measure 不能是同一列")
    if measure_type not in {"quantity", "ratio"}:
        raise ValueError("measure_type 只支持 quantity 或 ratio")
    if not is_numeric_dtype(df[measure]):
        raise ValueError(f"measure 列 {measure!r} 必须是数值类型")
    if df[measure].isna().any():
        raise ValueError(f"measure 列 {measure!r} 含 NaN，请先清理再分析")
    if analysis_method not in InsightFactoryDict:
        raise ValueError(
            "analysis_method 只支持："
            + ", ".join(sorted(InsightFactoryDict))
            + f"，收到 {analysis_method!r}"
        )


def _to_datetime(series: pd.Series, column: str) -> pd.Series:
    first = str(series.iloc[0])
    format = {
        4: "%Y",
        6: "%Y%m",
        7: "%Y-%m",
        8: "%Y%m%d",
        10: "%Y-%m-%d",
    }.get(len(first), "%Y-%m-%d")
    converted = pd.to_datetime(series, format=format, errors="coerce")
    if converted.isna().any():
        raise ValueError(
            f"breakdown 列 {column!r} 无法转换为时间序列，"
            f"示例值 {first!r}；Trend/ChangePoint 需要可解析的时间列"
        )
    return converted
