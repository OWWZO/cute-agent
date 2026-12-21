import asyncio

from cute_tool.tool.search_component.chapter import (
    merge_chapters,
    strip_appended_refusal,
    strip_leading_duplicate_title,
)


def test_strips_refusal_appended_after_complete_chapter():
    report = "# 报告\n\n" + ("有效内容。" * 200)
    refusal = "抱歉，系统检测到您当前输入的信息存在敏感内容，我无法响应您的请求，请检查后重新输入。"

    assert strip_appended_refusal(report + "\n\n" + refusal) == report


def test_keeps_short_refusal_only_answer():
    refusal = "抱歉，系统检测到您当前输入的信息存在敏感内容，我无法响应您的请求。"

    assert strip_appended_refusal(refusal) == refusal


def test_keeps_refusal_marker_inside_long_report():
    report = (
        "# 报告\n\n"
        + ("有效内容。" * 100)
        + "这里讨论系统为何会提示敏感内容。"
        + ("后续内容。" * 100)
    )

    assert strip_appended_refusal(report) == report.strip()


def test_strips_duplicate_chapter_title_from_summary():
    summary = "## 2026-12 OpenAI 官方最近动态\n\n核验后的正文。"

    assert (
        strip_leading_duplicate_title(summary, "2026-12 OpenAI 官方最近动态")
        == "核验后的正文。"
    )


def test_strips_duplicate_chapter_title_with_order_prefix():
    summary = "## 1. 2026-12 OpenAI 官方最近动态\n\n核验后的正文。"

    assert (
        strip_leading_duplicate_title(summary, "2026-12 OpenAI 官方最近动态")
        == "核验后的正文。"
    )


def test_keeps_summary_when_first_line_is_not_the_title():
    summary = "核验后的正文。\n\n补充说明。"

    assert (
        strip_leading_duplicate_title(summary, "2026-12 OpenAI 官方最近动态")
        == summary
    )


def test_merge_chapters_emits_single_chapter_heading():
    async def collect():
        chunks = []
        async for chunk in merge_chapters(
            query="研究主题",
            chapter_sections=[
                {
                    "id": "C1",
                    "title": "2026-12 OpenAI 官方最近动态",
                    "order": 1,
                    "summary": "## 2026-12 OpenAI 官方最近动态\n\n核验后的正文。",
                }
            ],
        ):
            chunks.append(chunk)
        return "".join(chunks)

    report = asyncio.run(collect())

    assert report.count("2026-12 OpenAI 官方最近动态") == 1
    assert "## 1. 2026-12 OpenAI 官方最近动态" in report
    assert "核验后的正文。" in report
