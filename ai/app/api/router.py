"""`/api/v1` 路由聚合（E.2-A3）。"""

from __future__ import annotations

from fastapi import APIRouter

from app.api.routes import (
    documents,
    generation,
    health,
    matches,
    meta,
    providers,
    resume_facts,
    verification,
)

api_router = APIRouter(prefix="/api/v1")
api_router.include_router(health.router)
api_router.include_router(meta.router)
api_router.include_router(documents.router)
api_router.include_router(matches.router)
api_router.include_router(resume_facts.router)
api_router.include_router(generation.router)
api_router.include_router(verification.router)
api_router.include_router(providers.router)
