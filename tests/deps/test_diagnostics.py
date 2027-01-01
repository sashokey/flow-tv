from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]


class Diagnostics(unittest.TestCase):
    def run_tool(self, message: str, status: int = 0) -> subprocess.CompletedProcess[str]:
        return subprocess.run([sys.executable, "-B", ROOT / "scripts/checked.py", sys.executable,
                               "-c", "import sys; print(sys.argv[1], file=sys.stderr); sys.exit(int(sys.argv[2]))",
                               message, str(status)], capture_output=True, text=True)

    def test_warning_fails_even_for_successful_tool(self) -> None:
        for message in ("lib.c:5:4: warning: bad conversion", "ResourceWarning: unclosed file",
                        "WARNING: missing generator", "warning: deprecated method", "2 warnings generated.",
                        "tool: Warning: unknown option", "warning[lint]: unexpected input"):
            result = self.run_tool(message)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(message, result.stderr)
            self.assertEqual(result.stdout, "")

    def test_clean_output_and_failure_status(self) -> None:
        self.assertEqual(self.run_tool("cc -Werror -Wformat -o warnings.o").returncode, 0)
        self.assertEqual(self.run_tool("compile failed", 17).returncode, 17)


if __name__ == "__main__":
    unittest.main()
