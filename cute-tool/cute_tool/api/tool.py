# -*- coding: utf-8 -*-
"""Tool API routes for Java HTTP/SSE calls.

Endpoints:
  /code_interpreter  /deepsearch  /web_fetch
  /embedding/text    /table_rag  /cal_engine  /auto_analysis  /nl2sql
  /sopRecall         /script_runner  /mragQuery
  /document_generate /slides_generate /excel_generator /template_filler
  /document_template /theme_designer
  /csv_processor /excel_reader /html_processor
  /word_reader /pdf_reader /image_ocr
"""

import asyncio
import contextvars
import json
import math
import os
import threading
import time
import uuid
from datetime import datetime

from dotenv import load_dotenv
from fastapi import APIRouter, HTTPException
from fastapi.responses import JSONResponse
from jinja2 import Template
from loguru import logger
from sse_starlette import ServerSentEvent, EventSourceResponse

from cute_tool.model.code import ActionOutput, CodeOuput
from cute_tool.model.context import RequestIdCtx
from cute_tool.model.protocal import (
    TableRAGRequest,
    AutoAnalysisRequest,
    CIRequest,
    CalEngineRequest,
    DeepSearchRequest,
    WebSearchRequest,
    NL2SQLRequest,
    SopChooseRequest,
    ScriptRunnerRequest,
    MultimodalRAGRequest,
    EmbeddingProxyRequest,
    EmbeddingProxyResponse,
    WebFetchRequest,
    DocgenRequest,
)
from cute_tool.tool.mrag.storage.models.mrag_session_model import MRagSessionModel
from cute_tool.tool.mrag.storage.models.mrag_turn_model import MRagTurnModel
from cute_tool.tool.mrag.storage.store_factory import (
    get_mrag_session_store,
    get_mrag_turn_store,
)
from cute_tool.tool.web_fetcher import WebFetchError, WebFetcher
from cute_tool.tool.code_interpreter_policy import CodeExecutionPermissionError
from cute_tool.util.file_name import normalize_report_file_name
from cute_tool.util.file_util import upload_file
from cute_tool.util.prompt_util import get_prompt
from cute_tool.util.middleware_util import RequestHandlerRoute
from cute_tool.util.sse import sse_response

load_dotenv()


router = APIRouter(route_class=RequestHandlerRoute)


def _error_response(status_code: int, message: str) -> JSONResponse:
    """Unified error response for Java clients."""
    return JSONResponse(status_code=status_code, content={"message": message})


def _normalize_vector(vector: list[float]) -> list[float]:
    """L2-normalize one vector."""
    if not vector:
        return vector
    norm = math.sqrt(sum(component * component for component in vector))
    if norm <= 0:
        return vector
    return [float(component / norm) for component in vector]


def _normalize_vector_batch(
    vectors: list[list[float]], normalize: bool
) -> list[list[float]]:
    """Optionally batch L2-normalize vectors."""
    if not normalize:
        return vectors
    return [_normalize_vector(vector) for vector in vectors]


@router.post("/code_interpreter")
async def post_code_interpreter(
    body: CIRequest,
):
    """代码解释器：SSE 流式返回代码/动作/最终结果。"""
    # 按需导入重型依赖，避免仅使用轻量路由时被 smolagents 等可选依赖阻塞。
    from cute_tool.tool.code_interpreter import code_interpreter_agent

    # 相对文件名补全为文件服务预览 URL
    if body.file_names:
        file_server_url = (
            os.getenv("FILE_SERVER_INTERNAL_URL") or os.getenv("FILE_SERVER_URL") or ""
        ).rstrip("/")
        for idx, f_name in enumerate(body.file_names):
            if not f_name.startswith("/") and not f_name.startswith("http"):
                body.file_names[idx] = (
                    f"{file_server_url}/preview/{body.request_id}/{f_name}"
                )

    async def _stream():
        """将 Agent 产出映射为 SSE 事件（CodeOuput / ActionOutput / 文本）。"""
        acc_content = ""
        acc_token = 0
        acc_time = time.time()
        try:
            # 上游同时可能产出代码快照、动作结果和普通文本；协议层保留三种事件的语义，
            # 只把普通文本按客户端要求聚合，避免 Java 侧丢失中间产物或把代码当正文重复拼接。
            async for chunk in code_interpreter_agent(
                task=body.task,
                file_names=body.file_names,
                request_id=body.request_id,
                report_file_name=body.file_name,
                stream=True,
                permission_profile=body.permission_profile,
            ):
                if isinstance(chunk, CodeOuput):
                    # 过程 Markdown 已由上游 str 事件推送；此处保留 code 快照与 .py 产物
                    yield ServerSentEvent(
                        data=json.dumps(
                            {
                                "requestId": body.request_id,
                                "code": chunk.code,
                                "fileInfo": chunk.file_list,
                                "step": getattr(chunk, "step", 0) or None,
                                "isFinal": False,
                            },
                            ensure_ascii=False,
                        )
                    )
                elif isinstance(chunk, ActionOutput):
                    # 最终结论 + 产物；正文也写入 data 便于 Java 累加
                    yield ServerSentEvent(
                        data=json.dumps(
                            {
                                "requestId": body.request_id,
                                "data": chunk.content,
                                "codeOutput": chunk.content,
                                "fileInfo": chunk.file_list,
                                "isFinal": True,
                            },
                            ensure_ascii=False,
                        )
                    )
                    yield ServerSentEvent(data="[DONE]")
                elif isinstance(chunk, str):
                    # 任务区 / 过程区 / 步骤思考 / 代码块 / 执行输出（对齐 auto_analysis）
                    acc_content += chunk
                    acc_token += 1
                    if body.stream_mode.mode == "general":
                        yield ServerSentEvent(
                            data=json.dumps(
                                {
                                    "requestId": body.request_id,
                                    "data": chunk,
                                    "isFinal": False,
                                },
                                ensure_ascii=False,
                            )
                        )
                    elif body.stream_mode.mode == "token":
                        if acc_token >= body.stream_mode.token:
                            yield ServerSentEvent(
                                data=json.dumps(
                                    {
                                        "requestId": body.request_id,
                                        "data": acc_content,
                                        "isFinal": False,
                                    },
                                    ensure_ascii=False,
                                )
                            )
                            acc_token = 0
                            acc_content = ""
                    elif body.stream_mode.mode == "time":
                        if time.time() - acc_time > body.stream_mode.time:
                            yield ServerSentEvent(
                                data=json.dumps(
                                    {
                                        "requestId": body.request_id,
                                        "data": acc_content,
                                        "isFinal": False,
                                    },
                                    ensure_ascii=False,
                                )
                            )
                            acc_time = time.time()
                            acc_content = ""
                    if body.stream_mode.mode in ["time", "token"] and acc_content:
                        yield ServerSentEvent(
                            data=json.dumps(
                                {
                                    "requestId": body.request_id,
                                    "data": acc_content,
                                    "isFinal": False,
                                },
                                ensure_ascii=False,
                            )
                        )
        except CodeExecutionPermissionError as exc:
            # 权限拒绝是可预期的业务终态，仍通过 SSE 发出结构化错误和 DONE，确保 Java
            # 侧能结束流并把拒绝原因展示给用户，而不是把它误判成网络断流。
            yield ServerSentEvent(
                data=json.dumps(
                    {
                        "requestId": body.request_id,
                        "data": exc.to_public_payload(),
                        "isFinal": True,
                    },
                    ensure_ascii=False,
                )
            )
            yield ServerSentEvent(data="[DONE]")

    if body.stream:
        # SSE 分支由生成器负责最终事件；非流式分支则消费完整结果并统一上传 markdown/HTML
        # 产物，两条路径共享同一工具调用但不混用响应协议。
        return sse_response(_stream())
    else:
        content = ""
        try:
            async for chunk in code_interpreter_agent(
                task=body.task,
                file_names=body.file_names,
                request_id=body.request_id,
                report_file_name=body.file_name,
                stream=body.stream,
                permission_profile=body.permission_profile,
            ):
                # stream=False yields a single RunResult from smolagents
                if hasattr(chunk, "output"):
                    content = str(chunk.output) if chunk.output is not None else ""
                    break
                if isinstance(chunk, str):
                    content += chunk
        except CodeExecutionPermissionError as exc:
            return JSONResponse(
                status_code=400,
                content={
                    "code": 400,
                    "data": exc.to_public_payload(),
                    "requestId": body.request_id,
                },
            )
        if not content:
            content = ""
        out_file_name = body.file_name or "code_output"
        out_file_type = getattr(body, "file_type", None) or "md"
        if out_file_type == "ppt":
            out_file_type = "html"
        if out_file_type == "md":
            out_file_name = normalize_report_file_name(
                out_file_name, "代码解释器输出.md"
            )
        file_info = []
        try:
            file_info.append(
                await upload_file(
                    content=content,
                    file_name=out_file_name,
                    request_id=body.request_id,
                    file_type=out_file_type,
                )
            )
        except Exception:
            # 非流式调用也要保留已经生成的正文，文件上传失败不能把成功结果变成 HTTP 500。
            logger.exception(
                "code_interpreter final report upload failed, request_id={}, file_name={}",
                body.request_id,
                out_file_name,
            )
        return {
            "code": 200,
            "data": content,
            "fileInfo": file_info,
            "requestId": body.request_id,
        }


@router.post("/deepsearch")
async def post_deepsearch(
    body: DeepSearchRequest,
):
    """深度搜索端点"""
    from cute_tool.tool.deepsearch import DeepSearch

    deepsearch = DeepSearch(engines=body.search_engines)

    async def _stream():
        async for chunk in deepsearch.run(
            query=body.query,
            request_id=body.request_id,
            max_loop=body.max_loop,
            stream=True,
            stream_mode=body.stream_mode,
        ):
            yield ServerSentEvent(data=chunk)
        yield ServerSentEvent(data="[DONE]")

    return sse_response(_stream())


@router.post("/web_search")
async def post_web_search(body: WebSearchRequest):
    """统一搜索入口；auto 模式与 Java WebSearch 的 provider 顺序一致。"""
    from dataclasses import asdict

    from cute_tool.tool.search_component.core.base import SearchProviderError
    from cute_tool.tool.search_component.core.normalize import truncate_snippet
    from cute_tool.tool.search_component.core.registry import get_default_registry
    from cute_tool.tool.search_component.core.router import SearchRouter

    if body.allowed_domains and body.blocked_domains:
        return JSONResponse(
            status_code=400,
            content={
                "code": 400,
                "message": "allowedDomains 与 blockedDomains 不能同时指定",
                "requestId": body.request_id,
            },
        )

    registry = get_default_registry()
    try:
        providers = registry.resolve_mode(body.mode)
    except KeyError:
        return JSONResponse(
            status_code=400,
            content={
                "code": 400,
                "message": f"unknown search mode: {body.mode}",
                "requestId": body.request_id,
            },
        )
    if not providers:
        return JSONResponse(
            status_code=502,
            content={
                "code": 502,
                "message": f"search mode '{body.mode}' has no configured provider",
                "requestId": body.request_id,
            },
        )

    router = SearchRouter(registry)
    try:
        result = await router.fallback(
            query=body.query,
            providers=providers,
            request_id=body.request_id,
            limit=body.max_results,
            allowed_domains=body.allowed_domains,
            blocked_domains=body.blocked_domains,
        )
    except SearchProviderError as exc:
        logger.warning(
            "web_search failed request_id={} mode={} error={}",
            body.request_id,
            body.mode,
            exc,
        )
        return JSONResponse(
            status_code=502,
            content={
                "code": 502,
                "message": str(exc),
                "attempts": [asdict(item) for item in exc.attempts],
                "requestId": body.request_id,
            },
        )

    return {
        "code": 200,
        "data": [
            {
                "title": doc.title,
                "url": doc.link,
                "snippet": truncate_snippet(doc.content, 500),
            }
            for doc in result.docs
            if doc.link
        ],
        "provider": result.provider,
        "attempts": [asdict(item) for item in result.attempts],
        "requestId": body.request_id,
    }


@router.post("/web_fetch")
async def post_web_fetch(body: WebFetchRequest):
    """单网页抓取端点，只返回提取后的完整正文。"""
    RequestIdCtx.request_id = body.request_id
    try:
        result = await WebFetcher().fetch(body)
        return {
            "code": 200,
            "data": result.to_response_data(),
            "requestId": body.request_id,
        }
    except WebFetchError as exc:
        logger.warning(
            "web_fetch request failed request_id={} status={} error_code={} stage={}: {}",
            body.request_id,
            exc.status_code,
            exc.error_code,
            exc.stage,
            exc,
        )
        error = {
            "code": exc.status_code,
            "message": str(exc),
            "errorCode": exc.error_code,
            "stage": exc.stage,
            "requestId": body.request_id,
        }
        if exc.upstream_status is not None:
            error["upstreamStatus"] = exc.upstream_status
        if exc.details:
            error["details"] = exc.details
        return JSONResponse(status_code=exc.status_code, content=error)
    except ValueError as exc:
        logger.warning(
            "web_fetch request_id={} invalid request: {}",
            body.request_id,
            exc,
        )
        return JSONResponse(
            status_code=400,
            content={
                "code": 400,
                "message": str(exc),
                "errorCode": "INVALID_WEB_FETCH_REQUEST",
                "stage": "request",
                "requestId": body.request_id,
            },
        )
    except Exception:
        logger.exception(
            "web_fetch request failed unexpectedly request_id={}",
            body.request_id,
        )
        return JSONResponse(
            status_code=502,
            content={
                "code": 502,
                "message": "web_fetch 服务异常",
                "errorCode": "WEB_FETCH_INTERNAL_ERROR",
                "stage": "service",
                "requestId": body.request_id,
            },
        )


@router.post("/embedding/text")
async def post_text_embedding(body: EmbeddingProxyRequest):
    """共享文本向量代理端点。"""
    from cute_tool.tool.mrag.embedding.text_embedding import get_text_embedding_model

    try:
        embedding_model = get_text_embedding_model()
        vectors = embedding_model.encode_text_batch(body.inputs)
        normalized_vectors = _normalize_vector_batch(vectors, body.normalize)
        dimension = len(normalized_vectors[0]) if normalized_vectors else None
        response = EmbeddingProxyResponse(
            vectors=normalized_vectors,
            dimension=dimension,
            model=os.getenv("TEXT_EMBEDDING_MODEL_NAME"),
        )
        return response.model_dump()
    except TimeoutError:
        logger.exception("embedding/text timeout")
        return _error_response(504, "共享文本向量服务调用超时")
    except Exception as exc:
        logger.exception("embedding/text failed")
        return _error_response(502, f"共享文本向量服务调用失败: {exc}")


@router.post("/table_rag")
async def post_table_rag(
    body: TableRAGRequest,
):
    """表结构/列值 RAG：only_recall 仅粗排，否则完整精排选 schema。"""
    from cute_tool.tool.table_rag import TableRAGAgent

    request_id = body.request_id
    query = body.query
    modelCodeList = body.model_code_list
    current_date_info = body.current_date_info
    schema_info = body.schema_info
    recall_type = body.recall_type
    use_vector = body.use_vector
    use_elastic = body.use_elastic

    table_rag = TableRAGAgent(
        request_id=request_id,
        query=query,
        modelCodeList=modelCodeList,
        current_date_info=current_date_info,
        schema_info=schema_info,
        user_info="",
        use_vector=use_vector,
        use_elastic=use_elastic,
    )

    # only_recall：只做向量/ES 粗排；否则走完整选表链路
    if recall_type == "only_recall":
        result = await table_rag.run_recall(query=query)
    else:
        result = await table_rag.run(query=query)
    content = result.get("choosed_schema", {})
    return {"code": 200, "data": content, "requestId": body.request_id}


@router.post("/cal_engine")
async def cal_engine(body: CalEngineRequest):
    """根据用户获取数据和用户 query 生成指标计算公式"""
    from cute_tool.util.llm_util import ask_llm

    prompt = Template(get_prompt("analysis")["cal_engine_prompt"]).render(
        query=body.query,
        data=body.data,
    )

    async for chunk in ask_llm(
        messages=prompt,
        model=os.getenv("CAL_ENGINE_MODEL", "qwen-vl-max"),
        only_content=True,
    ):
        expression = chunk
    return {
        "code": 200,
        "expression": expression,
        "request_id": body.request_id,
        "query": body.query,
    }


@router.post("/auto_analysis")
async def auto_analysis(body: AutoAnalysisRequest):
    """自动多步数据分析；stream 时在独立线程跑 Agent，经 Queue 推 SSE。"""
    from cute_tool.tool.auto_analysis import AutoAnalysisAgent

    if body.stream:
        queue = asyncio.Queue()

        async def _stream(queue):
            if not body.modelCodeList:
                yield ServerSentEvent(data="没有提供数据源，无法进行数据分析")
            else:
                while True:
                    data = await queue.get()
                    if data == "[DONE]":
                        yield ServerSentEvent(data=data)
                        break
                    if not isinstance(data, str):
                        data = json.dumps(data, ensure_ascii=False)
                    yield ServerSentEvent(data=data)

        if body.modelCodeList:
            asyncio.create_task(
                AutoAnalysisAgent(
                    queue=queue, max_steps=body.max_steps, stream=body.stream
                ).run(**body.model_dump())
            )
        return sse_response(_stream(queue))
    else:
        response = {"code": 200, "data": {}, "request_id": body.request_id}
        if not body.modelCodeList:
            response["data"] = "没有提供数据源，无法进行数据分析"
        else:
            response["data"] = await AutoAnalysisAgent(max_steps=body.max_steps).run(
                **body.model_dump()
            )
        return response


@router.post("/nl2sql")
async def post_nl2sql(body: NL2SQLRequest):
    """自然语言转 SQL（NL2SQL），支持 SSE 流式与一次性返回。"""
    from cute_tool.tool.nl2sql import NL2SQLAgent

    nl2sql_queue = asyncio.Queue()
    if body.stream:

        async def _stream(queue):
            if not body.query:
                yield ServerSentEvent(data="没有提供用户问题，无法进行nl2sql的执行")
            else:
                while True:
                    data = await queue.get()
                    if data == "[DONE]":
                        yield ServerSentEvent(data=data)
                        break
                    if not isinstance(data, str):
                        data = json.dumps(data, ensure_ascii=False)
                    yield ServerSentEvent(data=data)

        def run_task(context, queue, body: NL2SQLRequest):
            if body.query:
                context.run(lambda: asyncio.run(NL2SQLAgent(queue=queue).run(body)))

        thread = threading.Thread(
            target=run_task,
            args=(contextvars.copy_context(), nl2sql_queue, body),
            daemon=True,
        )
        thread.start()
        return sse_response(_stream(nl2sql_queue))
    else:
        response = {
            "code": 200,
            "data": {},
            "request_id": body.request_id,
            "status": "data",
        }
        if not body.query:
            response["err_msg"] = "没有提供用户问题，无法进行nl2sql的执行"
        else:
            response = await NL2SQLAgent().run(body)
        return response


@router.post("/sopRecall")
async def post_sop_recall(
    body: SopChooseRequest,
):
    """从候选 SOP 列表中按 query 语义择优，供 Plan 规划参考。"""
    from cute_tool.tool.plan_sop import PlanSOP

    request_id = body.request_id
    query = body.query
    sop_list = body.sop_list
    pl_sop = PlanSOP(request_id)
    sop_mode, choosed_sop_string = pl_sop.sop_choose(query=query, sop_list=sop_list)

    return {
        "code": 200,
        "data": {"sop_mode": sop_mode, "choosed_sop_string": choosed_sop_string},
        "requestId": body.request_id,
    }


@router.post("/script_runner")
async def post_script_runner(body: ScriptRunnerRequest):
    """skill 脚本执行端点"""
    from cute_tool.tool.script_runner import run_script_request

    response = await run_script_request(body)
    return response.model_dump(by_alias=True)


def _build_mrag_chunk(content: str, finish_reason: str | None = None) -> dict:
    """Unified error response for Java clients."""
    return {
        "id": "chatcmpl-mrag",
        "choices": [
            {
                "delta": {
                    "content": content,
                },
                "finishReason": finish_reason,
                "index": 0,
            }
        ],
        "created": int(time.time()),
        "model": "mrag-agent",
        "object": "chat.completion.chunk",
    }


def build_mrag_agent(kb_scope: str | list[str]):
    """按需加载 MRAG 实现，避免在未安装检索依赖时阻塞服务启动。"""
    from cute_tool.tool.mrag.query import AgenticRAG

    return AgenticRAG(kb_id=kb_scope, n_round=3)


def _normalize_kb_scope_list(kb_scope: str | list[str]) -> list[str]:
    """将单库/多库参数统一为非空 list。"""
    if isinstance(kb_scope, list):
        return [item for item in kb_scope if item]
    return [kb_scope] if kb_scope else []


def _build_session_title(question: str) -> str:
    """会话标题：问题截断到 24 字。"""
    normalized = question.strip()
    if len(normalized) <= 24:
        return normalized
    return f"{normalized[:24]}..."


def _build_answer_preview(answer: str) -> str:
    """答案预览：压空白后截断到 120 字。"""
    preview = " ".join(answer.strip().split())
    if len(preview) <= 120:
        return preview
    return f"{preview[:120]}..."


def _ensure_mrag_session(
    session_id: str, question: str, kb_scope: str | list[str]
) -> MRagSessionModel:
    """确保 MRAG 会话存在；不存在则按首轮问题创建。"""
    session_store = get_mrag_session_store()
    session = session_store.get_session(session_id)
    if session:
        return session

    normalized_scope = _normalize_kb_scope_list(kb_scope)
    now = datetime.now()
    session = MRagSessionModel(
        session_id=session_id,
        title=_build_session_title(question) or "新对话",
        kb_scope=normalized_scope,
        cover_kb_id=normalized_scope[0] if normalized_scope else None,
        latest_question=question,
        latest_answer_preview="",
        turn_count=0,
        status="RUNNING",
        create_time=now,
        modify_time=now,
    )
    session_store.create_session(session)
    return session


def _is_mrag_stage_event(chunk) -> bool:
    """细粒度过程事件：含 stage 字段，与 OpenAI chunk 区分。"""
    return isinstance(chunk, dict) and bool(chunk.get("stage"))


def _normalize_mrag_chunk(chunk) -> dict | None:
    """兼容 stage 事件、OpenAI SDK chunk、字典和纯文本。"""
    if chunk is None:
        return None

    if _is_mrag_stage_event(chunk):
        return chunk

    if isinstance(chunk, str):
        return _build_mrag_chunk(chunk)

    if isinstance(chunk, dict):
        choices = chunk.get("choices") or []
        if not choices:
            return chunk
        choice = choices[0] or {}
        delta = choice.get("delta") or {}
        return _build_mrag_chunk(
            delta.get("content", ""),
            choice.get("finishReason") or choice.get("finish_reason"),
        )

    choices = getattr(chunk, "choices", None)
    if choices:
        choice = choices[0]
        delta = getattr(choice, "delta", None)
        return _build_mrag_chunk(
            getattr(delta, "content", "") or "",
            getattr(choice, "finish_reason", None)
            or getattr(choice, "finishReason", None),
        )

    model_dump = getattr(chunk, "model_dump", None)
    if callable(model_dump):
        return _normalize_mrag_chunk(model_dump())

    return _build_mrag_chunk(str(chunk))


@router.post("/mragQuery")
async def post_mrag_query(body: MultimodalRAGRequest):
    """MRAG 多模态知识检索端点。"""
    kb_scope = body.resolve_kb_scope(os.getenv("DEFAULT_KB_ID", ""))
    if not kb_scope:
        raise HTTPException(status_code=500, detail="DEFAULT_KB_ID is not configured")

    agent = build_mrag_agent(kb_scope)
    session_id = body.session_id.strip()
    turn_store = get_mrag_turn_store() if session_id else None
    turn = None
    if session_id:
        _ensure_mrag_session(session_id, body.question, kb_scope)
        turn = MRagTurnModel(
            turn_id=f"mrag_turn_{uuid.uuid4().hex}",
            session_id=session_id,
            question=body.question,
            status="RUNNING",
            request_kb_scope=_normalize_kb_scope_list(kb_scope),
            request_image_urls=list(body.image_urls),
            create_time=datetime.now(),
            modify_time=datetime.now(),
        )
        turn_store.create_turn(turn)

    def generator():
        has_payload = False
        answer_parts = []
        process_parts = []
        raw_chunks = []
        final_status = "SUCCESS"
        error_message = ""
        request_id = (getattr(body, "request_id", None) or session_id or "").strip()

        def _emit_failure(message: str):
            """错误终态统一发两件事：一个 stage=error 事件 + 一个兼容 OpenAI 的 stop chunk。

            超时 / 异常 / 无有效输出三条路径原本各复制了这一段（含 finally 里的
            turn 落库），复制时漏一处就会让 Java 侧等不到结束事件而挂住。
            """
            nonlocal final_status, error_message
            final_status = "FAILED"
            error_message = message
            yield json.dumps(
                {
                    "requestId": request_id,
                    "stage": "error",
                    "data": message,
                    "isFinal": True,
                },
                ensure_ascii=False,
            )
            yield json.dumps(_build_mrag_chunk(message, "stop"), ensure_ascii=False)
        try:
            # MRAG 的 stage 事件直接透传，普通 OpenAI chunk 统一转成同一 JSON 形状；同时
            # 累积 answer/raw_chunks，流结束后写入 turn，保证实时显示和历史回放使用同一事实。
            chunks = (
                agent.run(
                    body.question,
                    body.image_urls,
                    include_retrieval_trace=True,
                )
                if body.include_retrieval_trace
                else agent.run(body.question, body.image_urls)
            )
            for chunk in chunks:
                payload = _normalize_mrag_chunk(chunk)
                if not payload:
                    continue
                has_payload = True
                if _is_mrag_stage_event(payload):
                    payload = {
                        **payload,
                        "requestId": request_id or payload.get("requestId"),
                    }
                    raw_chunks.append(payload)
                    stage = payload.get("stage")
                    data = payload.get("data") or ""
                    if stage in {"answer", "final"} and data:
                        # final 通常 data 为空（答案在 token 流）；answer 标题不算答案正文
                        if stage == "answer" and data.strip().startswith("# 生成答案"):
                            process_parts.append(data)
                        elif stage == "final":
                            pass
                        else:
                            answer_parts.append(data)
                    elif data:
                        process_parts.append(data)
                    yield json.dumps(payload, ensure_ascii=False)
                    if stage == "error" or payload.get("isFinal"):
                        if stage == "error":
                            final_status = "FAILED"
                            error_message = data or "MRAG 检索失败"
                    continue

                raw_chunks.append(payload)
                delta = ((payload.get("choices") or [{}])[0].get("delta") or {}).get(
                    "content", ""
                )
                if delta:
                    answer_parts.append(delta)
                yield json.dumps(payload, ensure_ascii=False)
        except TimeoutError:
            logger.exception("mragQuery timeout")
            for event in _emit_failure("MRAG 检索超时，请稍后重试。"):
                yield event
        except Exception as e:
            logger.exception("mragQuery failed")
            for event in _emit_failure(f"MRAG 检索失败：{e}"):
                yield event
        else:
            if not has_payload:
                for event in _emit_failure("MRAG 未返回有效内容。"):
                    yield event
        finally:
            if turn and turn_store:
                # 持久化放在 finally，覆盖成功、超时、异常和无有效输出四种终态；session 摘要
                # 只引用本轮最终答案预览，不把完整原始 chunk 塞进会话头记录。
                answer_markdown = "".join(answer_parts)
                turn.answer_markdown = answer_markdown
                turn.status = final_status
                turn.error_message = error_message
                turn.raw_chunks = raw_chunks
                turn.modify_time = datetime.now()
                turn_store.update_turn(turn)

                session_store = get_mrag_session_store()
                session = session_store.get_session(session_id)
                if session:
                    normalized_scope = _normalize_kb_scope_list(kb_scope)
                    if session.turn_count == 0:
                        session.title = (
                            _build_session_title(body.question) or session.title
                        )
                    session.kb_scope = normalized_scope
                    session.cover_kb_id = (
                        normalized_scope[0] if normalized_scope else None
                    )
                    session.latest_question = body.question
                    session.latest_answer_preview = _build_answer_preview(
                        answer_markdown or error_message
                    )
                    session.turn_count = len(turn_store.list_turns(session_id))
                    session.status = final_status
                    session.modify_time = datetime.now()
                    session_store.update_session(session)

        yield "[DONE]"

    return sse_response(generator())


# docgen 工具族注册表：tool_name -> (service 里的 runner 名, payload 归一化器种类)。
# 用名字而非对象引用，避免在模块导入期就加载 docgen.service 的重依赖。
# payload_kind: "file" -> _camel_file_payload（产物文件），"meta" -> _docgen_meta_payload（主题/模板等元数据）。
_DOCGEN_TOOLS: dict[str, tuple[str, str]] = {
    "document_generate": ("run_document_generate", "file"),
    "slides_generate": ("run_slides_generate", "file"),
    "excel_generator": ("run_excel_generator", "file"),
    "template_filler": ("run_template_filler", "file"),
    "document_template": ("run_document_template", "meta"),
    "theme_designer": ("run_theme_designer", "meta"),
}


def _tool_params(body: DocgenRequest) -> tuple[str | None, dict]:
    """把请求模型拆成 (request_id, 业务参数)。

    Pydantic 请求模型是外部协议边界；内部 service 统一用 snake_case，
    因此在这里一次性去掉 request_id/extra，避免每个工具族重复清洗。
    """
    data = body.model_dump(by_alias=False, exclude_none=False)
    request_id = data.pop("request_id", None) or getattr(body, "request_id", None)
    # 响应侧字段不应回流进业务参数。
    data.pop("extra", None)
    return request_id, data


async def _post_docgen(tool_name: str, body: DocgenRequest):
    """docgen 工具族统一入口：查表取 runner 与 payload 归一化器。

    原先是 8 个逐字相同的端点（只差 import 的符号名和日志串），
    新增第 9 个工具必须再复制 13 行；现在只需在 ``_DOCGEN_TOOLS`` 里登记。
    """
    from cute_tool.tool.docgen import service as docgen_service

    runner_name, payload_kind = _DOCGEN_TOOLS[tool_name]
    runner = getattr(docgen_service, runner_name)
    payload_fn = (
        _docgen_meta_payload if payload_kind == "meta" else _camel_file_payload
    )
    try:
        request_id, params = _tool_params(body)
        result = await runner(request_id, params)
        return JSONResponse(content={"requestId": request_id, **payload_fn(result)})
    except Exception as e:
        logger.exception(f"{tool_name} failed: {e}")
        return _error_response(400, str(e))


@router.post("/document_generate")
async def post_document_generate(body: DocgenRequest):
    """Generate a document (PDF/DOCX/HTML/Markdown)."""
    return await _post_docgen("document_generate", body)


@router.post("/slides_generate")
async def post_slides_generate(body: DocgenRequest):
    """Generate slides (PPTX)."""
    return await _post_docgen("slides_generate", body)


@router.post("/excel_generator")
async def post_excel_generator(body: DocgenRequest):
    """Generate an Excel workbook."""
    return await _post_docgen("excel_generator", body)



@router.post("/template_filler")
async def post_template_filler(body: DocgenRequest):
    """Fill a document template (Jinja2)."""
    return await _post_docgen("template_filler", body)


def _docgen_meta_payload(result: dict) -> dict:
    """Payload for docgen metadata tools (theme/template list etc.)."""
    out = (
        _camel_file_payload(result)
        if result.get("fileInfo")
        or result.get("outputPath")
        or result.get("output_path")
        else {
            "success": bool(result.get("success", True)),
            "message": result.get("message") or "ok",
            "fileInfo": [],
        }
    )
    # pass through useful keys for agent observation
    for k in (
        "templates",
        "template",
        "themes",
        "theme",
        "payload",
        "resolved",
        "lint_warnings",
        "colors",
        "usage",
        "saved",
        "deleted",
        "name",
        "kind",
        "path",
        "rendered",
        "variables",
        "chart_type",
        "format",
    ):
        if k in result:
            out[k] = result[k]
    return out


@router.post("/document_template")
async def post_document_template(body: DocgenRequest):
    return await _post_docgen("document_template", body)


@router.post("/theme_designer")
async def post_theme_designer(body: DocgenRequest):
    return await _post_docgen("theme_designer", body)


def _file_payload(result: dict) -> dict:
    """把 service 返回的 fileInfo 归一成 Java BaseTool 消费的 camelCase 结构。

    docread / docgen 两族共用同一份文件引用协议，原先各有一份逐字相同的
    拷贝；这里统一，避免某一族悄悄少归一化一个字段。
    """
    file_info = result.get("fileInfo") or result.get("file_info") or []
    norm_files = []
    for item in file_info:
        if not isinstance(item, dict):
            continue
        norm_files.append(
            {
                "fileName": item.get("fileName") or item.get("file_name"),
                "ossUrl": item.get("ossUrl") or item.get("oss_url"),
                "domainUrl": item.get("domainUrl") or item.get("domain_url"),
                "downloadUrl": item.get("downloadUrl") or item.get("download_url"),
                "fileSize": item.get("fileSize") or item.get("file_size") or 0,
            }
        )
    return {
        "success": bool(result.get("success", True)),
        "message": result.get("message") or "ok",
        "data": result.get("data"),
        "fileInfo": norm_files,
    }


async def _post_file_tool(family: str, tool_name: str, body: DocgenRequest):
    """docread 入口：查 RUNNERS 表执行并归一响应。

    ``family`` 仅用于日志和 404 文案。
    """
    from cute_tool.tool.docread.service import RUNNERS

    runner = RUNNERS.get(tool_name)
    if runner is None:
        return _error_response(404, f"unknown {family} tool: {tool_name}")
    try:
        request_id, params = _tool_params(body)
        result = await runner(request_id, params)
        payload = {"requestId": request_id, **_file_payload(result)}
        # 工具自身判定失败时用 400 让 Java 侧走错误分支，而不是 200 + success:false。
        status_code = 200 if result.get("success", True) else 400
        return JSONResponse(status_code=status_code, content=payload)
    except Exception as e:
        logger.exception(f"{tool_name} failed: {e}")
        return _error_response(400, str(e))


async def _post_docread(tool_name: str, body: DocgenRequest):
    return await _post_file_tool("docread", tool_name, body)


@router.post("/csv_processor")
async def post_csv_processor(body: DocgenRequest):
    return await _post_docread("csv_processor", body)


@router.post("/excel_reader")
async def post_excel_reader(body: DocgenRequest):
    return await _post_docread("excel_reader", body)


@router.post("/html_processor")
async def post_html_processor(body: DocgenRequest):
    return await _post_docread("html_processor", body)


@router.post("/word_reader")
async def post_word_reader(body: DocgenRequest):
    return await _post_docread("word_reader", body)


@router.post("/pdf_reader")
async def post_pdf_reader(body: DocgenRequest):
    return await _post_docread("pdf_reader", body)


@router.post("/image_ocr")
async def post_image_ocr(body: DocgenRequest):
    return await _post_docread("image_ocr", body)


def _camel_file_payload(result: dict) -> dict:
    """Normalize service payload keys for Java clients."""
    file_info = result.get("fileInfo") or result.get("file_info") or []
    # ensure camelCase keys inside fileInfo
    norm_files = []
    for f in file_info:
        if not isinstance(f, dict):
            continue
        norm_files.append(
            {
                "fileName": f.get("fileName") or f.get("file_name"),
                "ossUrl": f.get("ossUrl") or f.get("oss_url"),
                "domainUrl": f.get("domainUrl") or f.get("domain_url"),
                "downloadUrl": f.get("downloadUrl") or f.get("download_url"),
                "fileSize": f.get("fileSize") or f.get("file_size") or 0,
            }
        )
    out = {
        "success": bool(result.get("success", True)),
        "message": result.get("message") or "ok",
        "fileInfo": norm_files,
        "outputPath": result.get("outputPath") or result.get("output_path"),
        "stats": result.get("stats") or {},
        "warnings": result.get("warnings") or [],
    }
    if result.get("rendered") is not None:
        out["rendered"] = result.get("rendered")
    for k in (
        "format",
        "sheet_names",
        "file_size_bytes",
        "rendered_length",
        "variables_used",
        "output_format",
    ):
        if k in result:
            out[k] = result[k]
    return out
