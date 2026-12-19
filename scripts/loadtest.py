#!/usr/bin/env python3
"""P2-3：简易 HTTP 压测（标准库实现，无新增依赖）。

用途：对本地 Docker 栈做可重复的基线压测（默认经 Nginx HTTPS → 后端 → MySQL），
输出吞吐（RPS）、延迟分位（p50/p95/p99/max）与状态分布；结果只是开发机基线，
不等同于生产容量结论。

用法：
  # 业务读接口（需登录）：通过 Nginx HTTPS 打 /api/v1/jobs
  python scripts/loadtest.py --endpoint /api/v1/jobs --requests 300 --concurrency 15 \
      --env-file web/.env.e2e.local
  # 依赖探针（无需登录；每次都会访问数据库与 AI 服务）
  python scripts/loadtest.py --endpoint /api/v1/ready --requests 40 --concurrency 5 --no-auth

账号来源：环境变量 LOADTEST_EMAIL / LOADTEST_PASSWORD（或 --env-file 里的
E2E_EMAIL / E2E_PASSWORD）；密码不接受命令行参数，避免落进 shell 历史。
默认 https://127.0.0.1（本地自签证书，默认不校验证书；生产请加 --verify-tls）。
"""

from __future__ import annotations

import argparse
import http.client
import json
import os
import ssl
import sys
import threading
import time
from collections import Counter
from pathlib import Path
from urllib.parse import urlsplit


def load_env_file(path: str) -> dict[str, str]:
    values: dict[str, str] = {}
    file = Path(path)
    if not file.is_file():
        return values
    for line in file.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, value = stripped.split("=", 1)
        values[key.strip()] = value.strip()
    return values


def percentile(sorted_values: list[float], pct: float) -> float:
    if not sorted_values:
        return 0.0
    index = min(len(sorted_values) - 1, max(0, int(round((pct / 100.0) * (len(sorted_values) - 1)))))
    return sorted_values[index]


def main() -> int:
    parser = argparse.ArgumentParser(description="JobPilot 本地压测（标准库）")
    parser.add_argument("--base", default="https://127.0.0.1", help="服务地址（默认经 Nginx HTTPS）")
    parser.add_argument("--endpoint", default="/api/v1/jobs", help="压测的 GET 路径（默认 /api/v1/jobs）")
    parser.add_argument("--requests", type=int, default=200, help="总请求数（默认 200）")
    parser.add_argument("--concurrency", type=int, default=10, help="并发线程数（默认 10）")
    parser.add_argument("--warmup", type=int, default=3, help="预热请求数（不计入统计，默认 3）")
    parser.add_argument("--timeout", type=float, default=15.0, help="单请求超时秒（默认 15）")
    parser.add_argument("--no-auth", action="store_true", help="不登录（用于 /api/v1/ready）")
    parser.add_argument("--verify-tls", action="store_true", help="校验证书（默认不校验，仅本地自签）")
    parser.add_argument("--env-file", help="账号文件（如 web/.env.e2e.local，读取 E2E_EMAIL/E2E_PASSWORD）")
    parser.add_argument("--json-out", help="把汇总 JSON 写入文件")
    args = parser.parse_args()

    if args.requests < 1 or args.concurrency < 1:
        print("✗ --requests 与 --concurrency 必须 ≥ 1", file=sys.stderr)
        return 2
    if not args.endpoint.startswith("/"):
        print("✗ --endpoint 必须以 / 开头", file=sys.stderr)
        return 2

    parsed = urlsplit(args.base)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        print(f"✗ --base 非法：{args.base}", file=sys.stderr)
        return 2
    host = parsed.hostname
    port = parsed.port or (443 if parsed.scheme == "https" else 80)

    ssl_context: ssl.SSLContext | None = None
    if parsed.scheme == "https":
        ssl_context = ssl.create_default_context()
        if not args.verify_tls:
            ssl_context.check_hostname = False
            ssl_context.verify_mode = ssl.CERT_NONE

    def new_conn() -> http.client.HTTPConnection:
        if parsed.scheme == "https":
            return http.client.HTTPSConnection(host, port, timeout=args.timeout, context=ssl_context)
        return http.client.HTTPConnection(host, port, timeout=args.timeout)

    token = ""
    if not args.no_auth:
        env_values = {}
        if args.env_file:
            env_values = load_env_file(args.env_file)
        email = os.environ.get("LOADTEST_EMAIL") or env_values.get("E2E_EMAIL") or ""
        password = os.environ.get("LOADTEST_PASSWORD") or env_values.get("E2E_PASSWORD") or ""
        if not email or not password:
            print("✗ 缺少压测账号：设置 LOADTEST_EMAIL/LOADTEST_PASSWORD 或 --env-file（E2E_EMAIL/E2E_PASSWORD），"
                  "或对 /api/v1/ready 使用 --no-auth", file=sys.stderr)
            return 2
        login = new_conn()
        try:
            login.request(
                "POST", "/api/v1/auth/sessions",
                body=json.dumps({"email": email, "password": password}),
                headers={"Content-Type": "application/json", "Accept": "application/json"},
            )
            response = login.getresponse()
            raw = response.read()
            if response.status != 201:
                print(f"✗ 登录失败 HTTP {response.status}: {raw[:160].decode('utf-8', 'replace')}", file=sys.stderr)
                return 2
            token = (json.loads(raw).get("data") or {}).get("accessToken") or ""
            if not token:
                print("✗ 登录响应缺少 accessToken", file=sys.stderr)
                return 2
        except Exception as exc:  # noqa: BLE001 - 压测脚本需要明确报错
            print(f"✗ 登录请求异常：{type(exc).__name__}: {exc}", file=sys.stderr)
            return 2
        finally:
            login.close()

    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"

    # 预热：串行发少量请求，让连接/缓存/JIT 进入稳态
    warmup_conn = new_conn()
    try:
        for _ in range(max(args.warmup, 0)):
            warmup_conn.request("GET", args.endpoint, headers=headers)
            resp = warmup_conn.getresponse()
            resp.read()
    except Exception as exc:  # noqa: BLE001
        print(f"✗ 预热请求失败：{type(exc).__name__}: {exc}", file=sys.stderr)
        warmup_conn.close()
        return 1
    warmup_conn.close()

    lock = threading.Lock()
    pending = iter(range(args.requests))
    latencies: list[float] = []
    statuses: Counter[int] = Counter()
    errors: Counter[str] = Counter()
    start_gate = threading.Event()
    finished = threading.Event()

    def worker() -> None:
        conn = new_conn()
        start_gate.wait()
        try:
            while True:
                with lock:
                    try:
                        next(pending)
                    except StopIteration:
                        return
                started = time.perf_counter()
                try:
                    conn.request("GET", args.endpoint, headers=headers)
                    response = conn.getresponse()
                    response.read()
                    elapsed = time.perf_counter() - started
                    with lock:
                        latencies.append(elapsed)
                        statuses[response.status] += 1
                    if (response.getheader("Connection") or "").lower() == "close":
                        conn.close()
                        conn = new_conn()
                except Exception as exc:  # noqa: BLE001
                    with lock:
                        errors[type(exc).__name__] += 1
                        latencies.append(time.perf_counter() - started)
                    try:
                        conn.close()
                    except Exception:  # noqa: BLE001
                        pass
                    conn = new_conn()
        finally:
            try:
                conn.close()
            except Exception:  # noqa: BLE001
                pass

    threads = [threading.Thread(target=worker, daemon=True) for _ in range(min(args.concurrency, args.requests))]
    for thread in threads:
        thread.start()

    started_at = time.perf_counter()
    start_gate.set()
    for thread in threads:
        thread.join()
    total_elapsed = time.perf_counter() - started_at

    succeeded = sum(count for code, count in statuses.items() if 200 <= code < 300)
    non_2xx = sum(count for code, count in statuses.items() if not 200 <= code < 300)
    connection_errors = sum(errors.values())
    sorted_latencies = sorted(latencies)
    latency_ms = {
        "avg": round(1000.0 * sum(sorted_latencies) / len(sorted_latencies), 2) if sorted_latencies else 0.0,
        "p50": round(1000.0 * percentile(sorted_latencies, 50), 2),
        "p95": round(1000.0 * percentile(sorted_latencies, 95), 2),
        "p99": round(1000.0 * percentile(sorted_latencies, 99), 2),
        "max": round(1000.0 * sorted_latencies[-1], 2) if sorted_latencies else 0.0,
    }
    summary = {
        "base": args.base,
        "endpoint": args.endpoint,
        "auth": bool(token),
        "requests": args.requests,
        "concurrency": min(args.concurrency, args.requests),
        "elapsed_s": round(total_elapsed, 3),
        "rps": round(args.requests / total_elapsed, 2) if total_elapsed > 0 else 0.0,
        "ok": succeeded,
        "non_2xx": non_2xx,
        "connection_errors": connection_errors,
        "status_counts": {str(code): count for code, count in sorted(statuses.items())},
        "error_types": dict(errors),
        "latency_ms": latency_ms,
    }

    print(f"压测：GET {args.base}{args.endpoint} | 并发 {summary['concurrency']} | 请求 {args.requests}")
    print(f"耗时 {summary['elapsed_s']}s | 吞吐 {summary['rps']} req/s | 成功 {succeeded} | "
          f"非2xx {non_2xx} | 连接异常 {connection_errors}")
    print(f"延迟(ms)：avg {latency_ms['avg']} | p50 {latency_ms['p50']} | "
          f"p95 {latency_ms['p95']} | p99 {latency_ms['p99']} | max {latency_ms['max']}")
    print("状态分布：" + json.dumps(summary["status_counts"], ensure_ascii=False))
    print(json.dumps(summary, ensure_ascii=False))

    if args.json_out:
        Path(args.json_out).write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    ok = succeeded == args.requests and connection_errors == 0
    if not ok:
        print(f"✗ 存在失败请求（成功 {succeeded}/{args.requests}）", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
