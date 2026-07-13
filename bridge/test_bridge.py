"""Regression tests for normalized Codex rate-limit headers."""
import importlib.util
import pathlib
import unittest


BRIDGE_PATH = pathlib.Path(__file__).with_name("bridge.py")
spec = importlib.util.spec_from_file_location("vibegauge_bridge", BRIDGE_PATH)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class CodexLimitHeaderTests(unittest.TestCase):
    def test_primary_seven_day_window_is_weekly_not_five_hour(self):
        headers = {
            "x-codex-primary-used-percent": "18",
            "x-codex-primary-reset-at": "1784505833",
            "x-codex-primary-window-minutes": "10080",
            "x-codex-secondary-used-percent": "0",
            "x-codex-secondary-reset-at": "",
            "x-codex-secondary-window-minutes": "0",
        }

        limits = bridge.parse_codex_limits(headers)

        self.assertIsNone(limits["five_hour"]["pct"])
        self.assertIsNone(limits["five_hour"]["resets_at"])
        self.assertEqual(18, limits["weekly"]["pct"])
        self.assertEqual("2026-07-20T00:03:53Z", limits["weekly"]["resets_at"])
        self.assertEqual(10080, limits["weekly"]["window_minutes"])

    def test_legacy_primary_five_hour_and_secondary_weekly_remain_mapped(self):
        headers = {
            "x-codex-primary-used-percent": "12",
            "x-codex-primary-reset-at": "1783933200",
            "x-codex-primary-window-minutes": "300",
            "x-codex-secondary-used-percent": "42",
            "x-codex-secondary-reset-at": "1784505833",
            "x-codex-secondary-window-minutes": "10080",
        }

        limits = bridge.parse_codex_limits(headers)

        self.assertEqual(12, limits["five_hour"]["pct"])
        self.assertEqual(300, limits["five_hour"]["window_minutes"])
        self.assertEqual(42, limits["weekly"]["pct"])
        self.assertEqual(10080, limits["weekly"]["window_minutes"])


if __name__ == "__main__":
    unittest.main()
