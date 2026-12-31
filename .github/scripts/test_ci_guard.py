#!/usr/bin/env python3
"""Offline regression tests for ci_guard.py (Issue #94 false auto-close & resilience)."""

from __future__ import annotations

import io
import json
import os
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import patch

import sys

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import ci_guard  # noqa: E402


ISSUE_94_BODY = """
O CI de `ProjectNox-org/manga-fonte-extensoes` isolou **9** extensão(ões) com falha de build.

### Extensões afetadas

| Extensão | Chunk / Task | Resumo do erro |
|---|---|---|
| `src/all/ehentai` | chunk `8` · `:src:all:ehentai:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/all/hitomi` | chunk `5` · `:src:all:hitomi:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/all/pururin` | chunk `5` · `:src:all:pururin:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/pt/ascenderscan` | chunk `4` · `:src:pt:ascenderscan:compileReleaseKotlin` | No parameter with name 'chapterNumber' found. |
| `src/pt/inkscan` | chunk `2` · `:src:pt:inkscan:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/pt/mightyscan` | chunk `2` · `:src:pt:mightyscan:compileReleaseKotlin` | No parameter with name 'chapterNumber' found. |
| `src/pt/shadowmanga` | chunk `4` · `:src:pt:shadowmanga:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/pt/valkyuri` | chunk `16` · `:src:pt:valkyuri:kspReleaseKotlin` | HttpSource is no longer supported |
| `src/zh/ikmmh` | chunk `14` · `:src:zh:ikmmh:compileReleaseKotlin` | No parameter with name 'chapterNumber' found. |
""".strip()


class CiGuardIssue94RegressionTest(unittest.TestCase):
    def test_extract_issue_affected_modules(self):
        mods = ci_guard.extract_issue_affected_modules(ISSUE_94_BODY)
        self.assertEqual(
            mods,
            {
                "src/all/ehentai",
                "src/all/hitomi",
                "src/all/pururin",
                "src/pt/ascenderscan",
                "src/pt/inkscan",
                "src/pt/mightyscan",
                "src/pt/shadowmanga",
                "src/pt/valkyuri",
                "src/zh/ikmmh",
            },
        )

    def test_extract_modules_from_matrix(self):
        matrix = json.dumps({
            "chunk": [
                {
                    "number": 1,
                    "modules": [
                        ":src:pt:lermangas:assembleRelease",
                        ":src:pt:mightyscan:assembleRelease",
                        ":lib-multisrc:madara:assembleRelease",
                    ],
                }
            ]
        })
        mods = ci_guard.extract_modules_from_matrix(matrix)
        self.assertEqual(
            mods,
            {"src/pt/lermangas", "src/pt/mightyscan", "lib-multisrc/madara"},
        )

    def test_partial_build_zero_failures_keeps_issue_open(self):
        report = {
            "allow_publish": True,
            "failed_count": 0,
            "failures": [],
            "total_catalog_count": 1920,
            "failed_pct": 0.0,
        }
        open_issue = {"number": 94, "body": ISSUE_94_BODY}
        calls: list[tuple[str, str]] = []

        def fake_gh(method, url, token, payload=None):
            calls.append((method, url))
            if method == "GET":
                return 200, [open_issue]
            return 200, {}

        with tempfile.NamedTemporaryFile(mode="w+", delete=False) as tf:
            summary_path = tf.name
        try:
            with patch.object(ci_guard, "_gh_request", side_effect=fake_gh), patch.dict(
                os.environ, {"GITHUB_STEP_SUMMARY": summary_path}
            ):
                result = ci_guard.sync_issue(
                    report=report,
                    repo_name="ProjectNox-org/manga-fonte-extensoes",
                    run_url="https://example.invalid/run/2",
                    token="tok",
                    shared_paths=[],
                    repo_root=Path("."),
                    built_modules={"src/pt/lermangas"},
                    is_full_build=False,
                )
            self.assertEqual(result, "kept_open:#94")
            self.assertEqual(len(calls), 1)  # Only GET; no comment, no PATCH close
            summary = Path(summary_path).read_text(encoding="utf-8")
            self.assertIn("mantida aberta", summary)
            self.assertIn("src/pt/mightyscan", summary)
        finally:
            Path(summary_path).unlink(missing_ok=True)

    def test_partial_build_rebuilding_all_pending_closes_issue(self):
        report = {"allow_publish": True, "failed_count": 0, "failures": []}
        pending = ci_guard.extract_issue_affected_modules(ISSUE_94_BODY)
        calls: list[tuple[str, str]] = []

        def fake_gh(method, url, token, payload=None):
            calls.append((method, url))
            if method == "GET":
                return 200, [{"number": 94, "body": ISSUE_94_BODY}]
            return 200, {}

        with patch.object(ci_guard, "_gh_request", side_effect=fake_gh):
            result = ci_guard.sync_issue(
                report=report,
                repo_name="ProjectNox-org/manga-fonte-extensoes",
                run_url="https://example.invalid/run/3",
                token="tok",
                shared_paths=[],
                repo_root=Path("."),
                built_modules=pending,
                is_full_build=False,
            )
        self.assertEqual(result, "closed:#94")
        self.assertTrue(any(m == "PATCH" for m, _ in calls))

    def test_full_build_zero_failures_closes_issue(self):
        report = {"allow_publish": True, "failed_count": 0, "failures": []}

        def fake_gh(method, url, token, payload=None):
            if method == "GET":
                return 200, [{"number": 94, "body": ISSUE_94_BODY}]
            return 200, {}

        with patch.object(ci_guard, "_gh_request", side_effect=fake_gh):
            result = ci_guard.sync_issue(
                report=report,
                repo_name="ProjectNox-org/manga-fonte-extensoes",
                run_url="https://example.invalid/run/4",
                token="tok",
                shared_paths=[],
                repo_root=Path("."),
                built_modules=set(),
                is_full_build=True,
            )
        self.assertEqual(result, "closed:#94")

    def test_partial_build_new_failure_preserves_previously_pending(self):
        report = {
            "allow_publish": True,
            "failed_count": 1,
            "failures": [
                {
                    "unit": "src/en/example",
                    "module": "src/en/example",
                    "chunk": "1",
                    "task": ":src:en:example:compileReleaseKotlin",
                    "error_summary": "boom",
                }
            ],
            "total_catalog_count": 1920,
            "failed_pct": 0.05,
        }
        patched_body: list[str] = []

        def fake_gh(method, url, token, payload=None):
            if method == "GET":
                return 200, [{"number": 94, "body": ISSUE_94_BODY}]
            if method == "PATCH" and payload:
                patched_body.append(payload["body"])
            return 200, {}

        with patch.object(ci_guard, "_gh_request", side_effect=fake_gh), patch.object(
            ci_guard, "detect_recent_shared_lib_commits", return_value=[]
        ):
            result = ci_guard.sync_issue(
                report=report,
                repo_name="ProjectNox-org/manga-fonte-extensoes",
                run_url="https://example.invalid/run/5",
                token="tok",
                shared_paths=[],
                repo_root=Path("."),
                built_modules={"src/en/example", "src/pt/ascenderscan"},
                is_full_build=False,
            )
        self.assertEqual(result, "updated:#94")
        self.assertTrue(patched_body)
        body = patched_body[0]
        self.assertIn("`src/en/example`", body)
        self.assertIn("`src/pt/mightyscan`", body)
        self.assertNotIn("`src/pt/ascenderscan`", body)  # rebuilt and succeeded

    def test_gh_request_retries_transient_503_and_does_not_retry_401(self):
        attempts = {"count": 0}

        class FakeResp:
            status = 200

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return b"[]"

        def flaky_urlopen(req, timeout=20):
            attempts["count"] += 1
            if attempts["count"] == 1:
                raise urllib.error.HTTPError(
                    req.full_url, 503, "Service Unavailable", hdrs=None, fp=io.BytesIO(b"temp")
                )
            return FakeResp()

        with patch("urllib.request.urlopen", side_effect=flaky_urlopen), patch("time.sleep"):
            status, body = ci_guard._gh_request("GET", "https://api.github.com/test", "tok")
        self.assertEqual(status, 200)
        self.assertEqual(body, [])
        self.assertEqual(attempts["count"], 2)

        auth_attempts = {"count": 0}

        def auth_fail(req, timeout=20):
            auth_attempts["count"] += 1
            raise urllib.error.HTTPError(
                req.full_url, 401, "Unauthorized", hdrs=None, fp=io.BytesIO(b"bad token")
            )

        with patch("urllib.request.urlopen", side_effect=auth_fail), patch("time.sleep"):
            status, _ = ci_guard._gh_request("GET", "https://api.github.com/test", "tok")
        self.assertEqual(status, 401)
        self.assertEqual(auth_attempts["count"], 1)

    def test_parse_gradle_extracts_ksp_and_chapter_number_errors(self):
        log = "\n".join([
            "> Task :src:all:hitomi:kspReleaseKotlin FAILED",
            "e: [ksp] /work/src/all/hitomi/Hitomi.kt:44: @Source class must derive from KeiSource",
            "> Task :src:pt:mightyscan:compileReleaseKotlin FAILED",
            "e: file:///work/src/pt/mightyscan/Dto.kt:237:17 No parameter with name 'chapterNumber' found.",
            "FAILURE: Build completed with 2 failures.",
        ])
        parsed = ci_guard.analyze_gradle_log(log, chunk="5", exit_code=1, requested_modules=[])
        mods = {f["unit"] for f in parsed["failures"]}
        self.assertEqual(mods, {"src/all/hitomi", "src/pt/mightyscan"})


if __name__ == "__main__":
    unittest.main()
