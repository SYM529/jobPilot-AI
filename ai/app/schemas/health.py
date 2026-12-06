"""健康检查相关模型（E.2-A3）。

两套形状并存是有意的：

- `LegacyHealthResponse`：保持既有 `/health` 的 JSON 契约不变（status/service/env）；
- `ApiHealthResponse`：`/api/v1/health` 的新形状（status/service/time），与后端对齐。

二者都只描述**进程自身**，不包含数据库或其它依赖状态。
"""

from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field


class LegacyHealthResponse(BaseModel):
    """既有 `/health` 的响应（字段顺序与含义保持不变）。"""

    model_config = ConfigDict(extra="forbid")

    status: str = Field(description="固定 ok：进程可处理请求")
    service: str = Field(description="服务名")
    env: str = Field(description="运行环境标识")


class ApiHealthResponse(BaseModel):
    """`/api/v1/health` 的响应。"""

    model_config = ConfigDict(extra="forbid")

    status: str = Field(description="固定 ok：进程可处理请求")
    service: str = Field(description="服务名")
    time: str = Field(description="采样时刻（UTC ISO-8601，以 Z 结尾）")
