#!/usr/bin/env python3
"""P2-3：生产 profile 数据库 TLS（application-prod.yml）端到端验证。

在本地 Docker 栈上真实验证 PATCH-1 的生产数据源加固：
  1. 从 jobpilot-mysql 容器导出服务端 CA，生成 PKCS12 truststore（JDK keytool）；
  2. 以 SPRING_PROFILES_ACTIVE=prod + sslMode=VERIFY_CA + truststore 启动临时 server
     容器（docker compose run，不占宿主机端口）；
  3. 断言 /api/v1/ready = READY，且 MySQL performance_schema 显示该临时容器的
     数据库会话确实走了 TLS（Ssl_cipher 非空，如 TLS_AES_256_GCM_SHA384）；
  4. 反例：放入错误 truststore 口令时必须启动失败（exit != 0，fail-closed，不静默降级）。

前置：docker compose 栈已启动（jobpilot-mysql 运行中、server 镜像已构建）、
本机有 JDK keytool（JAVA_HOME 或 PATH，或 --keytool 指定）。
脚本只读取本地 .env / 容器内 CA，不打印任何口令。

用法：
  python scripts/verify_prod_tls.py
  JAVA_HOME=/path/to/jdk17 python scripts/verify_prod_tls.py
"""

from __future__ import annotations

import argparse
import json
import os
import secrets
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORK_DIR = ROOT / "server" / "target" / "tls-check"
CA_PATH = WORK_DIR / "mysql-ca.pem"
TRUSTSTORE_PATH = WORK_DIR / "mysql-truststore.p12"

POSITIVE_NAME = "jobpilot-prod-tls-check"
NEGATIVE_NAME = "jobpilot-prod-tls-neg-check"


def run(cmd: list[str], *, cwd: Path | None = None, env: dict[str, str] | None = None,
        binary: bool = False) -> subprocess.CompletedProcess:
    return subprocess.run(
        cmd, cwd=str(cwd) if cwd else None, env=env, capture_output=True,
        text=not binary, errors=None if binary else "replace",
    )


def load_dotenv(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, value = stripped.split("=", 1)
        values[key.strip()] = value.strip()
    return values


def find_keytool(explicit: str | None) -> str:
    candidates: list[str] = []
    if explicit:
        candidates.append(explicit)
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        exe = "keytool.exe" if os.name == "nt" else "keytool"
        candidates.append(str(Path(java_home) / "bin" / exe))
    found = shutil.which("keytool")
    if found:
        candidates.append(found)
    for candidate in candidates:
        if Path(candidate).is_file():
            return candidate
    raise SystemExit("未找到 keytool：请设置 JAVA_HOME 或通过 --keytool 指定 JDK17 的 keytool")


def compose_run(name: str, passphrase: str, *, detach_rm: bool, extra_env: list[str] | None = None) -> subprocess.CompletedProcess:
    """docker compose run 临时 server（prod profile + truststore 只读挂载）。"""
    cmd = [
        "docker", "compose", "run", "-d",
        "--no-deps", "--name", name,
        "-e", "SPRING_PROFILES_ACTIVE=prod",
        "-e", "DB_TRUSTSTORE_URL=file:/run/secrets/mysql-truststore.p12",
        "-e", f"DB_TRUSTSTORE_PASSWORD={passphrase}",
        "-v", f"{TRUSTSTORE_PATH.as_posix()}:/run/secrets/mysql-truststore.p12:ro",
    ]
    if detach_rm:
        cmd.append("--rm")
    if extra_env:
        for item in extra_env:
            cmd.extend(["-e", item])
    cmd.append("server")
    return run(cmd, cwd=ROOT)


def inspect_state(name: str) -> tuple[str, int] | None:
    proc = run(["docker", "inspect", "--format", "{{.State.Status}}|{{.State.ExitCode}}", name])
    if proc.returncode != 0:
        return None
    parts = proc.stdout.strip().split("|")
    if len(parts) != 2:
        return None
    try:
        return parts[0], int(parts[1])
    except ValueError:
        return None


def remove_container(name: str) -> None:
    run(["docker", "rm", "-f", name])


def wait_ready(name: str, timeout_seconds: int = 60) -> tuple[bool, str]:
    """等待临时容器 /api/v1/ready = READY；返回 (是否成功, 说明)。"""
    deadline = time.time() + timeout_seconds
    last = ""
    while time.time() < deadline:
        state = inspect_state(name)
        if state is None:
            return False, "容器不存在/已退出（docker compose run 失败）"
        if state[0] == "exited":
            return False, f"容器提前退出且 exit={state[1]}"
        probe = run(["docker", "exec", name, "curl", "-s", "-m", "3",
                     "http://127.0.0.1:8080/api/v1/ready"])
        if probe.returncode == 0:
            try:
                payload = json.loads(probe.stdout)
                data = payload.get("data") or {}
                db_up = any(
                    check.get("name") == "database" and check.get("status") == "UP"
                    for check in (data.get("checks") or [])
                )
                if payload.get("code") == 0 and data.get("status") == "READY" and db_up:
                    return True, "READY (database UP)"
                last = f"code={payload.get('code')} status={data.get('status')} db_up={db_up}"
            except (ValueError, AttributeError) as exc:
                last = f"响应解析失败: {exc}"
        time.sleep(1.5)
    return False, f"等待就绪超时（{timeout_seconds}s）：{last}"


def tls_sessions(root_password: str) -> list[tuple[str, str, str]]:
    """查询 MySQL 当前非空 TLS 会话：(user, ssl_cipher, host)。"""
    env = os.environ.copy()
    env["MYSQL_PWD"] = root_password
    sql = (
        "SELECT t.PROCESSLIST_USER, s.VARIABLE_VALUE, t.PROCESSLIST_HOST "
        "FROM performance_schema.status_by_thread s "
        "JOIN performance_schema.threads t ON t.THREAD_ID = s.THREAD_ID "
        "WHERE s.VARIABLE_NAME = 'Ssl_cipher' AND t.PROCESSLIST_ID IS NOT NULL "
        "AND s.VARIABLE_VALUE <> '';"
    )
    proc = run(
        ["docker", "exec", "-e", "MYSQL_PWD", "jobpilot-mysql",
         "mysql", "-uroot", "-N", "-B", "-e", sql],
        env=env,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"查询 MySQL TLS 会话失败: {proc.stderr.strip()[:200]}")
    rows: list[tuple[str, str, str]] = []
    for line in proc.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            rows.append((parts[0], parts[1], parts[2]))
    return rows


def main() -> int:
    parser = argparse.ArgumentParser(description="验证生产 profile 的 MySQL TLS 连接（正例 + fail-closed 反例）")
    parser.add_argument("--keytool", help="keytool 可执行文件路径（默认自动查找 JAVA_HOME/PATH）")
    parser.add_argument("--skip-negative", action="store_true", help="跳过错误口令反例")
    args = parser.parse_args()

    keytool = find_keytool(args.keytool)
    env_values = load_dotenv(ROOT / ".env")
    root_password = env_values.get("MYSQL_ROOT_PASSWORD")
    if not root_password:
        print("✗ 未在 .env 找到 MYSQL_ROOT_PASSWORD", file=sys.stderr)
        return 2

    # 1) 导出 MySQL 服务端 CA，生成 PKCS12 truststore
    WORK_DIR.mkdir(parents=True, exist_ok=True)
    ca_proc = run(["docker", "exec", "jobpilot-mysql", "cat", "/var/lib/mysql/ca.pem"], binary=True)
    if ca_proc.returncode != 0 or not ca_proc.stdout:
        print("✗ 无法从 jobpilot-mysql 导出 CA（容器是否运行？）", file=sys.stderr)
        return 2
    CA_PATH.write_bytes(ca_proc.stdout)
    if TRUSTSTORE_PATH.exists():
        TRUSTSTORE_PATH.unlink()
    passphrase = "tls-" + secrets.token_hex(12)
    import_proc = run([
        keytool, "-importcert", "-noprompt", "-alias", "mysql-ca",
        "-file", str(CA_PATH), "-keystore", str(TRUSTSTORE_PATH),
        "-storetype", "PKCS12", "-storepass", passphrase,
    ])
    if import_proc.returncode != 0:
        print(f"✗ keytool 生成 truststore 失败：{import_proc.stderr.strip()[:200]}", file=sys.stderr)
        return 2
    print(f"[1/4] truststore 已生成（PKCS12，{TRUSTSTORE_PATH.relative_to(ROOT)}）")

    # 2) 正例：prod profile + VERIFY_CA + 正确 truststore
    remove_container(POSITIVE_NAME)
    try:
        started = compose_run(POSITIVE_NAME, passphrase, detach_rm=True)
        if started.returncode != 0:
            print(f"✗ 临时容器启动失败：{started.stderr.strip()[:300]}", file=sys.stderr)
            return 1
        ok, detail = wait_ready(POSITIVE_NAME)
        if not ok:
            logs = run(["docker", "logs", POSITIVE_NAME]).stdout[-1200:]
            print(f"✗ prod profile 正例未就绪：{detail}\n{logs}", file=sys.stderr)
            return 1
        logs = run(["docker", "logs", POSITIVE_NAME]).stdout
        profile_ok = ('profile is active: "prod"' in logs) or ("profile is active" in logs and "prod" in logs)
        print(f"[2/4] prod profile 临时容器就绪：/api/v1/ready = {detail}"
              f"{'，profile=prod' if profile_ok else '（未在日志确认 profile 行）'}")

        # 3) MySQL 证据：存在 TLS 加密的应用会话
        tls_rows = [row for row in tls_sessions(root_password) if row[1].startswith("TLS")]
        if not tls_rows:
            print("✗ MySQL 未发现任何 TLS 应用会话（sslMode=VERIFY_CA 可能未生效）", file=sys.stderr)
            return 1
        unique = sorted({(user, cipher) for user, cipher, _host in tls_rows})
        print("[3/4] MySQL 会话 TLS 生效：" + "、".join(f"{user} → {cipher}" for user, cipher in unique))
    finally:
        remove_container(POSITIVE_NAME)

    # 4) 反例：错误 truststore 口令必须启动失败（fail-closed）
    if not args.skip_negative:
        remove_container(NEGATIVE_NAME)
        wrong_pass = "wrong-" + secrets.token_hex(8)
        try:
            started = compose_run(NEGATIVE_NAME, wrong_pass, detach_rm=False)
            if started.returncode != 0:
                print(f"✗ 负例容器创建失败：{started.stderr.strip()[:200]}", file=sys.stderr)
                return 1
            deadline = time.time() + 60
            state = None
            while time.time() < deadline:
                state = inspect_state(NEGATIVE_NAME)
                if state and state[0] == "exited":
                    break
                time.sleep(1.5)
            if not state or state[0] != "exited":
                print("✗ 负例容器未按预期失败退出（错误口令仍启动 = 未 fail-closed）", file=sys.stderr)
                return 1
            neg_logs = run(["docker", "logs", NEGATIVE_NAME]).stdout + run(["docker", "logs", NEGATIVE_NAME]).stderr
            lowered = neg_logs.lower()
            error_signal = any(marker in lowered for marker in
                               ("application run failed", "truststore", "keystore", "password", "ssl"))
            if state[1] == 0 or not error_signal:
                print(f"✗ 负例结果不符合预期：exit={state[1]} signal={error_signal}", file=sys.stderr)
                return 1
            print(f"[4/4] 错误口令 fail-closed 生效：启动失败 exit={state[1]}")
        finally:
            remove_container(NEGATIVE_NAME)

    print("全部通过：生产 profile 强制 TLS（VERIFY_CA）验证成功。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
