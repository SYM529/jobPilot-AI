"""文档解析相关的数据模型（E.3-A）。"""

from __future__ import annotations

from typing import Literal, Optional

from pydantic import BaseModel, ConfigDict


class ExtractResponse(BaseModel):
    """解析响应。

    - `status=succeeded` ⇒ `text` 必非空；
    - `status=failed` ⇒ `reason` 必非空（机器可读原因码）。

    Spring 侧据此写 parse_status，**不会**把 failed 当作成功。
    """

    model_config = ConfigDict(extra="forbid")

    status: Literal["succeeded", "failed"]
    text: Optional[str] = None
    reason: Optional[str] = None
