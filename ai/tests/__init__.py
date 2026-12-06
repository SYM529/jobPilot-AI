"""AI 服务测试包（E.2-A3）。

为什么用标准库 `unittest` 而不是 pytest：
当前 `.venv` 只安装了运行期依赖（`requirements.lock` 中无 pytest、无 httpx），
而本阶段**禁止安装依赖**。`unittest` 是标准库，无需安装即可执行，
且 pytest 后续引入时可直接复用这些用例。

运行方式（在 `ai/` 目录下）：
    .venv/Scripts/python.exe -m unittest discover -s tests -v
"""
