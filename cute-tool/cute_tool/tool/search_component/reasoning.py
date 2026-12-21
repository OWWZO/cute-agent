# -*- coding: utf-8 -*-
# =====================
#
# Author: liumin.423
# Date:   2025/7/9
# =====================
"""DeepSearch 检索后推理：判断是否需要继续搜、生成下一轮子查询。"""

import json
import os
from json_repair import repair_json

from cute_tool.tool.search_component.time_filter import current_date_context
from cute_tool.util.llm_util import ask_llm
from cute_tool.util.llm_util import resolve_openai_compat_env
from cute_tool.util.prompt_util import get_prompt
from cute_tool.util.log_util import timer


@timer()
async def search_reasoning(
    request_id: str,
    query: str,
    content: str,
    history_query_list: list = [],
    date_scope: dict | None = None,
):
    """基于已检索内容推理：是否足够回答 / 还需搜什么。返回结构化 dict。"""
    if not request_id or not query or not content:
        return {}

    llm_config = resolve_openai_compat_env("DEEPSEARCH")
    model = os.getenv("SEARCH_REASONING_MODEL", "gpt-4.1")
    current_date, current_timezone = current_date_context()
    prompt = get_prompt("deepsearch")["reasoning_prompt"]
    prompt_content = prompt.format(
        query=query,
        sub_queries=history_query_list,
        content=content,
        date=current_date,
        timezone=current_timezone,
        date_scope=json.dumps(date_scope or {}, ensure_ascii=False),
    )
    content = ""
    async for chunk in ask_llm(
        messages=prompt_content,
        model=model,
        stream=True,
        only_content=True,  # 只返回内容
        api_base=llm_config["api_base"],
        api_key=llm_config["api_key"],
    ):
        if chunk:
            content += chunk
    content_clean = json.loads(repair_json(content))
    return _parser(request_id, content_clean)


def _parser(request_id, reasoning: dict) -> dict:
    reasoning_dict = {
        "request_id": request_id,
        "rewrite_query": reasoning.get("rewrite_query", ""),
        "reason": reasoning.get("reason", ""),
    }
    if reasoning.get("is_answer", "") in [1, "1"]:
        reasoning_dict["is_verify"] = "1"
    else:
        reasoning_dict["is_verify"] = "0"
    return reasoning_dict


if __name__ == "__main__":
    pass
