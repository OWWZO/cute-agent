# -*- coding: utf-8 -*-
# =====================
#
# Author: liumin.423
# Date:   2025/7/7
# =====================
"""FastAPI 路由聚合：按 CUTE_TOOL_ROLE 装配 api / sandbox / all。"""

from fastapi import APIRouter

from cute_tool.service_role import get_service_role


def build_api_router() -> APIRouter:
    """按进程角色组装 /v1 路由。

    - all：单进程全量（默认，兼容旧启动方式）
    - sandbox：仅 shell session + code_execution + desktop_session（应 workers=1）
    - api：其余工具 + 把 shell/code_execution/desktop_session 反代到 CUTE_SANDBOX_URL
    """
    role = get_service_role()
    api_router = APIRouter(prefix="/v1")

    if role == "sandbox":
        from .sandbox_routes import router as sandbox_router
        from .shell_routes import router as shell_router

        api_router.include_router(sandbox_router, prefix="/tool", tags=["sandbox"])
        api_router.include_router(shell_router, prefix="/shell", tags=["shell"])
        return api_router

    from .tool import router as tool_router
    from .file_manage import router as file_router
    from .sop import router as sop_router
    from .home import router as home_router
    from .home_transfer import router as home_transfer_router
    from .home_batch import router as home_batch_router
    from cute_tool.tool.mrag.api.routes.document import router as document_router
    from cute_tool.tool.mrag.api.routes.history import router as mrag_history_router

    api_router.include_router(tool_router, prefix="/tool", tags=["tool"])
    api_router.include_router(file_router, prefix="/file_tool", tags=["file_manage"])
    api_router.include_router(sop_router, tags=["sop"])
    api_router.include_router(home_router, prefix="/home", tags=["home"])
    api_router.include_router(home_transfer_router, prefix="/home", tags=["home-transfer"])
    api_router.include_router(home_batch_router, prefix="/home", tags=["home-batch"])
    api_router.include_router(document_router, tags=["documents"])
    api_router.include_router(mrag_history_router, tags=["mrag_history"])

    if role == "api":
        from .sandbox_proxy import router as sandbox_proxy_router
        from .shell_proxy import router as shell_proxy_router

        api_router.include_router(
            sandbox_proxy_router, prefix="/tool", tags=["sandbox-proxy"]
        )
        api_router.include_router(
            shell_proxy_router, prefix="/shell", tags=["shell-proxy"]
        )
    else:
        from .sandbox_routes import router as sandbox_router
        from .shell_routes import router as shell_router

        api_router.include_router(sandbox_router, prefix="/tool", tags=["sandbox"])
        api_router.include_router(shell_router, prefix="/shell", tags=["shell"])

    return api_router


# 兼容：from cute_tool.api import api_router（create_app 启动时再 build，避免 import 期读错 env）
def __getattr__(name: str):
    if name == "api_router":
        return build_api_router()
    raise AttributeError(name)
