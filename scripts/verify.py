"""JobPilot AI 一键验证脚本。

依次执行：
1. 后端 `mvn -B test`（自动注入标准测试库环境变量，包含 JDBC 集成测试）；
2. AI `python -m unittest discover -s tests`；
3. 前端 `npm run build`（含 vue-tsc 类型检查）。

用法：
    python scripts/verify.py
    python scripts/verify.py --skip-backend
    python scripts/verify.py --test-env-file C:\\path\\to\\.env.test

标准测试库凭据文件默认从以下位置读取（可用 --test-env-file 覆盖）：
    Windows: %LOCALAPPDATA%\\JobPilot\\secrets\\.env.test
    其它:    ~/.config/jobpilot/.env.test

脚本不会打印任何密钥；缺失凭据时给出明确提示并以非 0 退出。
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def default_env_file() -> Path:
    if os.name == "nt":
        local = os.environ.get("LOCALAPPDATA")
        base = Path(local) if local else Path.home() / "AppData" / "Local"
        return base / "JobPilot" / "secrets" / ".env.test"
    return Path.home() / ".config" / "jobpilot" / ".env.test"


def load_env_file(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        values[key.strip()] = value.strip()
    return values


def require(values: dict[str, str], key: str) -> str:
    value = values.get(key, "").strip()
    if not value:
        raise SystemExit(f"测试凭据缺少 {key}（文件：{values.get('__path__', '?')}）")
    return value


TEST_DB_CONTAINER = "jobpilot-mysql-test"


def ensure_test_container() -> None:
    """确保测试库容器在运行：已停止时尝试 docker start 并等待健康。

    测试库使用独立编排（docker-compose.test.yml），不会随 Docker Desktop
    自动拉起；这里提供可自愈路径，避免使用者只看到 Docker 原始报错。
    """
    running = subprocess.run(
        ["docker", "inspect", "-f", "{{.State.Running}}", TEST_DB_CONTAINER],
        capture_output=True, text=True)
    if running.returncode == 0 and running.stdout.strip() == "true":
        return
    start = subprocess.run(
        ["docker", "start", TEST_DB_CONTAINER], capture_output=True, text=True)
    if start.returncode != 0:
        raise SystemExit(
            f"测试库容器 {TEST_DB_CONTAINER} 未运行且启动失败："
            f"{start.stderr.strip() or '容器不存在或 docker 不可用'}\n"
            f"请先执行：docker start {TEST_DB_CONTAINER}"
            "（首次使用：docker compose -f docker-compose.test.yml up -d）"
        )
    deadline = time.time() + 60
    while time.time() < deadline:
        health = subprocess.run(
            ["docker", "inspect", "-f", "{{.State.Health.Status}}", TEST_DB_CONTAINER],
            capture_output=True, text=True)
        if health.returncode == 0 and health.stdout.strip() == "healthy":
            return
        time.sleep(2)
    raise SystemExit(
        f"测试库容器 {TEST_DB_CONTAINER} 启动后 60s 内未就绪；"
        f"请检查 docker logs {TEST_DB_CONTAINER}")


def resolve_fingerprint(env: dict[str, str]) -> tuple[str, str]:
    """优先使用已有环境变量；否则从测试库容器查询 @@server_uuid / @@hostname。"""
    uuid = env.get("TEST_DB_SERVER_UUID", "").strip()
    hostname = env.get("TEST_DB_HOSTNAME", "").strip()
    if uuid and hostname:
        return uuid, hostname
    if shutil.which("docker") is None:
        raise SystemExit(
            "缺少 TEST_DB_SERVER_UUID / TEST_DB_HOSTNAME，且未找到 docker；"
            "请显式导出这两个变量后重试。"
        )
    ensure_test_container()
    root_password = env.get("TEST_MYSQL_ROOT_PASSWORD", "")
    command = [
        "docker", "exec", TEST_DB_CONTAINER,
        "mysql", "-h127.0.0.1", "-P3306", "-uroot",
        f"-p{root_password}", "-N", "-e",
        "SELECT @@server_uuid, @@hostname",
    ]
    result = subprocess.run(command, capture_output=True, text=True)
    if result.returncode != 0:
        raise SystemExit(
            f"无法从 {TEST_DB_CONTAINER} 读取实例指纹："
            f"{result.stderr.strip() or '容器未运行或凭据不匹配'}"
        )
    parts = result.stdout.strip().split()
    if len(parts) != 2:
        raise SystemExit(f"实例指纹输出不符合预期：{result.stdout!r}")
    return parts[0], parts[1]


def executable_command(executable: str) -> list[str]:
    """Windows 下 .cmd/.bat 需要经 cmd.exe 启动（CreateProcess 不能直接执行）。"""
    if os.name == "nt" and Path(executable).suffix.lower() in {".cmd", ".bat"}:
        return ["cmd.exe", "/c", executable]
    return [executable]


def run_step(name: str, command: list[str], cwd: Path, env: dict[str, str] | None = None) -> None:
    print(f"\n=== {name} ===")
    print(f"> {' '.join(command)}")
    started = time.time()
    result = subprocess.run(command, cwd=cwd, env=env)
    elapsed = time.time() - started
    if result.returncode != 0:
        raise SystemExit(f"{name} 失败（退出码 {result.returncode}，耗时 {elapsed:.1f}s）")
    print(f"{name} 通过（{elapsed:.1f}s）")


def backend_env(test_env_file: Path) -> dict[str, str]:
    values = load_env_file(test_env_file)
    values["__path__"] = str(test_env_file)
    port = require(values, "TEST_MYSQL_PORT")
    database = require(values, "TEST_MYSQL_DATABASE")
    user = require(values, "TEST_MYSQL_USER")
    password = require(values, "TEST_MYSQL_PASSWORD")
    uuid, hostname = resolve_fingerprint(values)

    env = os.environ.copy()
    env.update(
        {
            "DB_HOST": "127.0.0.1",
            "DB_PORT": port,
            "DB_NAME": database,
            "DB_USER": user,
            "DB_PASSWORD": password,
            "TEST_DB_SERVER_UUID": uuid,
            "TEST_DB_HOSTNAME": hostname,
        }
    )
    return env


def main() -> int:
    parser = argparse.ArgumentParser(description="JobPilot AI 一键验证")
    parser.add_argument(
        "--test-env-file",
        default=os.environ.get("JOBPILOT_TEST_ENV_FILE", str(default_env_file())),
        help="标准测试库凭据文件",
    )
    parser.add_argument("--skip-backend", action="store_true", help="跳过后端测试")
    parser.add_argument("--skip-ai", action="store_true", help="跳过 AI 测试")
    parser.add_argument("--skip-web", action="store_true", help="跳过前端构建")
    args = parser.parse_args()

    failures: list[str] = []
    started = time.time()

    if not args.skip_backend:
        test_env_file = Path(args.test_env_file)
        if not test_env_file.is_file():
            print(f"未找到测试库凭据文件：{test_env_file}", file=sys.stderr)
            print("请使用 --test-env-file 指定，或先配置标准测试库。", file=sys.stderr)
            return 2
        mvn = shutil.which("mvn")
        if mvn is None:
            print("未找到 mvn（请先配置 JDK 17 与 Maven）", file=sys.stderr)
            return 2
        try:
            env = backend_env(test_env_file)
            run_step(
                "后端全量测试",
                executable_command(mvn) + ["-B", "test"],
                ROOT / "server",
                env,
            )
        except SystemExit as error:
            failures.append(str(error))
            print(str(error), file=sys.stderr)

    if not args.skip_ai:
        try:
            run_step(
                "AI 全量测试",
                [sys.executable, "-m", "unittest", "discover", "-s", "tests"],
                ROOT / "ai",
            )
        except SystemExit as error:
            failures.append(str(error))
            print(str(error), file=sys.stderr)

    if not args.skip_web:
        npm = shutil.which("npm")
        if npm is None:
            failures.append("未找到 npm")
            print("未找到 npm（请先安装 Node.js >=22.12）", file=sys.stderr)
        else:
            try:
                run_step(
                    "前端类型检查与构建",
                    executable_command(npm) + ["run", "build"],
                    ROOT / "web",
                )
                run_step(
                    "前端组件级单测",
                    executable_command(npm) + ["run", "test:unit"],
                    ROOT / "web",
                )
            except SystemExit as error:
                failures.append(str(error))
                print(str(error), file=sys.stderr)

    elapsed = time.time() - started
    if failures:
        print(f"\n验证失败（{len(failures)} 项，{elapsed:.1f}s）：")
        for failure in failures:
            print(f"- {failure}")
        return 1
    print(f"\n全部验证通过（{elapsed:.1f}s）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
