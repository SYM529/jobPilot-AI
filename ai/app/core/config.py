"""应用配置：全部来自环境变量（E.2-A3）。

环境变量前缀 `JOBPILOT_AI_`，例如 `JOBPILOT_AI_ENV=dev`。

安全约定：
- 代码中**不写任何真实密钥**，也不提供密钥的默认值；
- 密钥字段使用 `SecretStr`，保证 `repr()` / 日志不会打印明文；
- 本阶段不创建 `.env`；仓库内只存在 `.env.example`（不含真实值）；
- 缺少可选配置时使用安全默认（例如鉴权默认关闭），
  但"默认关闭"≠"可用"：`internal_hmac_enabled=False` 时不得放行任何内部调用。
"""

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="JOBPILOT_AI_",
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "jobpilot-ai"
    app_env: str = "local"
    log_level: str = "INFO"
    service_port: int = 8000

    #: 对外 API 版本前缀；集中在此，避免各路由硬编码。
    api_prefix: str = "/api/v1"

    #: 内部 HMAC 鉴权开关。默认关闭（安全默认）；由部署环境显式开启。
    #: 无论开关如何，关闭时都不得放行任何内部调用（fail-closed）。
    internal_hmac_enabled: bool = False

    #: 内部 HMAC 密钥。**无默认值**；未配置即为 None，绝不回落到硬编码值。
    #: 使用 SecretStr 以防日志/异常信息泄露明文。
    internal_hmac_secret: SecretStr | None = Field(default=None)

    #: 内部调用允许的时间偏差（秒）。超窗一律拒绝（E.4-A）。
    internal_hmac_max_skew_seconds: int = Field(default=300, ge=30, le=1800)

    #: 内部 HTTP 调用的默认超时（秒）；外部语义审查使用独立的 semantic_timeout_seconds。
    http_timeout_seconds: float = Field(default=10.0, gt=0, le=60)

    #: T6 语义审查 provider：none（默认，NOT_CONFIGURED）| openai_compatible。
    semantic_provider: str = "none"

    #: OpenAI 兼容接口基地址（例如 https://api.example.com/v1）；provider 启用时必填。
    semantic_base_url: str | None = None

    #: provider 密钥；使用 SecretStr，日志/异常不会打印明文。兼容无鉴权的本地服务。
    semantic_api_key: SecretStr | None = Field(default=None)

    #: 模型名（provider 启用时必填）。
    semantic_model: str | None = None

    #: 单次审查调用超时（秒）。
    semantic_timeout_seconds: float = Field(default=30.0, gt=0, le=120)

    #: 输出 token 上限（审查结论是短 JSON，不需要很大）。
    semantic_max_output_tokens: int = Field(default=1200, ge=64, le=4096)

    #: BYOK（E.24-A）：是否允许 http 基地址（仅本地开发；生产必须 false）。
    credential_allow_http: bool = False


settings = Settings()
