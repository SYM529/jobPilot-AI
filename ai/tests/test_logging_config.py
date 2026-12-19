"""P2-2 结构化日志配置单测。"""

import json
import logging
import sys
import unittest

from app.core.logging_config import JsonFormatter, configure_logging


class LoggingConfigTest(unittest.TestCase):
    def test_formatter_outputs_single_line_json_with_fields(self) -> None:
        record = logging.LogRecord(
            "app.test", logging.INFO, __file__, 1, "hello %s", ("world",), None
        )
        line = JsonFormatter("jobpilot-ai").format(record)
        self.assertNotIn("\n", line)
        data = json.loads(line)
        self.assertEqual(data["level"], "INFO")
        self.assertEqual(data["logger"], "app.test")
        self.assertEqual(data["service"], "jobpilot-ai")
        self.assertEqual(data["message"], "hello world")
        self.assertTrue(data["ts"].endswith("Z"))

    def test_formatter_includes_stack_on_exception(self) -> None:
        try:
            1 / 0
        except ZeroDivisionError:
            record = logging.LogRecord(
                "app.test", logging.ERROR, __file__, 1, "boom", (), sys.exc_info()
            )
        data = json.loads(JsonFormatter("jobpilot-ai").format(record))
        self.assertIn("ZeroDivisionError", data.get("stack", ""))

    def test_configure_is_idempotent_and_routes_uvicorn_to_root(self) -> None:
        root = logging.getLogger()
        configure_logging("jobpilot-ai", "INFO")
        first = len(root.handlers)
        configure_logging("jobpilot-ai", "INFO")
        self.assertEqual(len(root.handlers), first)

        for name in ("uvicorn", "uvicorn.error", "uvicorn.access"):
            logger = logging.getLogger(name)
            self.assertEqual(logger.handlers, [])
            self.assertTrue(logger.propagate)


if __name__ == "__main__":
    unittest.main()
