"""BYOK E2E 专用 mock LLM（OpenAI 兼容 Chat Completions）。

仅用于本地端到端验证：绑定 0.0.0.0 供 AI 容器经 host.docker.internal 访问，
不进入生产代码。按请求体里的提示词区分两类响应：

- 连接测试（system 含 "Reply with the single word: ok"）：返回 "ok"；
- 语义审查：返回 status 由环境变量 E2E_MOCK_REVIEW_STATUS 决定（默认 CLEAN），
  CLEAN 时 issues 为空，满足服务端「结论与明细一致」契约。

用法：python mock-llm.py <port>
"""

import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

REVIEW_STATUS = os.environ.get("E2E_MOCK_REVIEW_STATUS", "CLEAN").upper()
if REVIEW_STATUS not in ("CLEAN", "MINOR_ISSUES", "MUST_FIX", "UNCERTAIN"):
    REVIEW_STATUS = "CLEAN"


def _review_content() -> str:
    if REVIEW_STATUS == "CLEAN":
        issues = []
    elif REVIEW_STATUS == "UNCERTAIN":
        issues = []
    else:
        issues = [
            {
                "location": "第 1 段",
                "problem": "mock 测试注入的问题",
                "severity": "minor" if REVIEW_STATUS == "MINOR_ISSUES" else "must_fix",
                "fix": "请人工核对 mock 提示的问题",
            }
        ]
    return json.dumps(
        {
            "status": REVIEW_STATUS,
            "issues": issues,
            "note": f"mock semantic review: {REVIEW_STATUS}",
        },
        ensure_ascii=False,
    )


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def _send(self, payload: dict) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0) or 0)
        raw = self.rfile.read(length)
        try:
            body = json.loads(raw or b"{}")
        except Exception:
            body = {}
        messages = body.get("messages", [])
        joined = json.dumps(messages, ensure_ascii=False)
        if "Reply with the single word: ok" in joined or '"ping"' in joined:
            content = "ok"
        else:
            content = _review_content()
        self._send(
            {
                "id": "chatcmpl-mock",
                "object": "chat.completion",
                "model": body.get("model", "mock-model"),
                "choices": [
                    {
                        "index": 0,
                        "message": {"role": "assistant", "content": content},
                        "finish_reason": "stop",
                    }
                ],
            }
        )

    def do_GET(self):
        if self.path.endswith("/models"):
            self._send(
                {
                    "object": "list",
                    "data": [{"id": "mock-model", "object": "model"}],
                }
            )
        else:
            self.send_response(404)
            self.end_headers()


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18081
    print(f"mock llm on 0.0.0.0:{port} status={REVIEW_STATUS}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", port), Handler).serve_forever()
