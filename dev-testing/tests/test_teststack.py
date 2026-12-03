"""Shell boundary checks; no running PostgreSQL or Rust build required."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class TestStackScripts(unittest.TestCase):
    def test_environment_selects_this_worktree_and_preserves_chosen_port(self):
        result = subprocess.run(
            ["bash", "-c", 'source "$1"; printf "%s\\n" "$OLS4_HOME" "$PGDATA" "$PGPORT" "$OLS_POSTGRES_PORT"',
             "bash", str(ROOT / "dev-testing/postgres-env.sh")],
            env={**os.environ, "OLS4_HOME": "/another/checkout", "PGDATA": "/existing/cluster",
                 "PGPORT": "5433", "OLS_POSTGRES_PORT": "55432"},
            check=True, capture_output=True, text=True,
        )
        self.assertEqual(result.stdout.splitlines(),
                         [str(ROOT), str(ROOT / ".teststack/postgres/data"), "55432", "55432"])

    def test_pipeline_stops_when_rdf_conversion_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            java = base / "java"
            java.write_text("#!/bin/sh\nexit 17\n")
            java.chmod(0o755)
            output = base / "output with spaces"
            output.mkdir()
            result = subprocess.run(
                ["bash", str(ROOT / "dev-testing/create_datafiles.sh"), "unused.json", str(output)],
                env={**os.environ, "PATH": f"{base}:{os.environ['PATH']}"},
                capture_output=True, text=True,
            )
            self.assertEqual(result.returncode, 17, result.stderr)
            self.assertNotIn("linker:", result.stdout)

    def test_local_loader_requests_recursive_discovery(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            python = base / "python3"
            python.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            python.chmod(0o755)
            data = base / "testcase output"
            result = subprocess.run(
                ["bash", str(ROOT / "dev-testing/load_test_into_postgres.sh"), str(data)],
                env={**os.environ, "PATH": f"{base}:{os.environ['PATH']}"},
                check=True, capture_output=True, text=True,
            )
            args = result.stdout.splitlines()
            self.assertEqual(args[0], str(ROOT / "dataload/load_into_postgres.py"))
            self.assertEqual(args[2], str(data))
            self.assertIn("--recursive", args)

    def test_output_cannot_contain_source_or_input(self):
        for output in (ROOT, ROOT / "testcases", ROOT / ".teststack/postgres/data"):
            with self.subTest(output=output):
                result = subprocess.run(
                    ["bash", str(ROOT / "dev-testing/teststack.sh"),
                     "testcases/owl2-primer/minimal.json", str(output)],
                    capture_output=True, text=True,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Refusing to clean output directory", result.stderr)


if __name__ == "__main__":
    unittest.main()
