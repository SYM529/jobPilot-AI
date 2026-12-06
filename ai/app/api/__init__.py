"""API 路由包（E.2-A3）。

对外暴露 `api_router`（已带 `/api/v1` 前缀）；应用入口只需 include 一次。
新增业务路由时在 `app/api/routes/` 下建模块并在 `router.py` 注册，
不要在 `main.py` 里直接挂路由，避免版本前缀散落。
"""

from app.api.router import api_router

__all__ = ["api_router"]
