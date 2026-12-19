"""结构化日志配置（P2-2）：把应用与 uvicorn 日志统一为 JSON 行。

设计：
- 输出字段：ts（UTC ISO8601，毫秒）/ level / logger / service / message，
  异常时追加 stack（traceback 文本）；
- 不引入第三方依赖（仅标准库 logging/json），与 server 侧 JSON 日志风格对齐；
- 幂等：重复调用不会叠加 handler；uvicorn 的 uvicorn / uvicorn.error /
  uvicorn.access 三个 logger 的默认 handler 被移除并向上传播到 root，
  由同一个 JSON handler 输出。
"""

import json
import logging
from datetime import datetime, timezone


class JsonFormatter(logging.Formatter):
    """把 LogRecord 渲染为单行 JSON。"""

    def __init__(self, service: str) -> None:
        super().__init__()
        self._service = service

    def format(self, record: logging.LogRecord) -> str:
        ts = (
            datetime.fromtimestamp(record.created, tz=timezone.utc)
            .isoformat(timespec="milliseconds")
            .replace("+00:00", "Z")
        )
        payload = {
            "ts": ts,
            "level": record.levelname,
            "logger": record.name,
            "service": self._service,
            "message": record.getMessage(),
        }
        if record.exc_info:
            payload["stack"] = self.formatException(record.exc_info)
        return json.dumps(payload, ensure_ascii=False)


class _JsonStreamHandler(logging.StreamHandler):
    """标记为 JobPilot JSON handler，便于幂等识别。"""


def configure_logging(service: str, level: str = "INFO") -> None:
    """配置 root + uvicorn logger 输出 JSON 日志（幂等）。"""
    level_no = getattr(logging, str(level).upper(), logging.INFO)
    root = logging.getLogger()
    handler = next(
        (h for h in root.handlers if isinstance(h, _JsonStreamHandler)), None
    )
    if handler is None:
        handler = _JsonStreamHandler()
        root.addHandler(handler)
    handler.setFormatter(JsonFormatter(service))
    root.setLevel(level_no)

    for name in ("uvicorn", "uvicorn.error", "uvicorn.access"):
        logger = logging.getLogger(name)
        logger.handlers = []
        logger.propagate = True
        logger.setLevel(level_no)
