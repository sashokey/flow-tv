from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from typing import override

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from inputs import parse_lock

from test_patches import invoke

ROOT = Path(__file__).resolve().parents[1]
OUT = Path(sys.argv.pop(1)).resolve()
MODULE = Path("crates/svpflow2/src")


def ignored_metadata(directory: str, names: list[str]) -> set[str]:
    return {".git", "__pycache__"}


class StrictChecks(unittest.TestCase):
    @override
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.project = self.base / "project"
        shutil.copytree(ROOT, self.project, ignore=ignored_metadata)
        self.env = os.environ.copy()
        self.env.pop("PYTHONWARNINGS", None)

    def execute(self, *args: str | Path) -> subprocess.CompletedProcess[str]:
        return subprocess.run(args, cwd=self.project, env=self.env, text=True, capture_output=True)

    def test_replaced_sdk_after_extraction(self) -> None:
        host = self.base / "host"
        host.mkdir()
        for name in ("go", "bin", "android-37.0"):
            (host / name).symlink_to(OUT / "host" / name, target_is_directory=True)
        platform = host / "android-37.2"
        platform.mkdir()
        (platform / "android.jar").write_bytes(b"other SDK")
        result = self.execute("bash", "-c", '. scripts/host-env.sh "$1"', "test", self.base)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("android.jar", result.stderr)

    def test_replaced_javac(self) -> None:
        javac = self.base / "javac"
        javac.write_text("#!/bin/sh\necho javac 1.0\n")
        javac.chmod(0o755)
        self.env["PATH"] = str(self.base) + os.pathsep + self.env["PATH"]
        result = self.execute("bash", "-c", '. scripts/host-env.sh "$1"', "test", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("javac", result.stderr)

    def test_replaced_compiler_modules(self) -> None:
        java = shutil.which("javac")
        if java is None:
            self.fail("javac missing")
        binaries = self.base / "bin"
        binaries.mkdir()
        for name in ("javac", "java"):
            shutil.copyfile(Path(java).resolve().with_name(name), binaries / name)
            (binaries / name).chmod(0o755)
        (self.base / "lib").mkdir()
        (self.base / "lib/modules").write_bytes(b"other compiler")
        self.env["PATH"] = str(binaries) + os.pathsep + self.env["PATH"]
        result = self.execute("bash", "-c", '. scripts/host-env.sh "$1"', "test", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("modules", result.stderr)

    def test_bad_finder_arguments(self) -> None:
        binary = self.base / "finder"
        result = self.execute("bash", "-ec", '. scripts/native-warnings.sh; compile_native clang "$@"',
                              "test", "-fobjc-arc", "-framework", "AppKit",
                              "-framework", "UniformTypeIdentifiers", "mac/tests/FinderActionTests.m", "-o", binary)
        self.assertEqual(result.returncode, 0, result.stderr)
        movie = self.base / "movie.mkv"
        movie.touch()
        self.assertEqual(self.execute(binary, movie, movie).returncode, 1)
        self.assertEqual(self.execute(binary).returncode, 1)

    def test_cgo_warning(self) -> None:
        source = self.project / "mac/internal/platform/bridge.m"
        with source.open("a") as stream:
            stream.write("\nvoid probe(int unused_argument) {}\n")
        result = self.execute("bash", "-c", "cd mac && . ../scripts/mac-env.sh && go build ./internal/platform")
        self.assertIn("unused parameter 'unused_argument'", result.stderr)
        self.assertNotEqual(result.returncode, 0)

    def test_native_diagnostics(self) -> None:
        source = self.project / "mac/internal/platform/bridge.m"
        command = ("bash", "-c", "cd mac && . ../scripts/mac-env.sh && go build ./internal/platform")
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stderr)
        probes = """
int narrow(long long x) { return x; }
int *misaligned(char *p) { return (int *)p; }
int overflow(void) { int values[2] = {0, 0}; return values[2]; }
int unchecked(int *p) { return p[2]; }
int stack(int n) { int values[n]; return sizeof(values) > 0; }
"""
        with source.open("a") as stream:
            stream.write(probes)
        results = [self.execute(*command)]
        for compiler in ("clang++", OUT / "tools/android-ndk-r30/toolchains/llvm/prebuilt/darwin-x86_64/bin/armv7a-linux-androideabi34-clang++"):
            path = self.project / "android/tests/Probe.cpp"
            path.write_text(probes)
            results.append(self.execute("bash", "-ec",
                '. scripts/native-warnings.sh; "$1" -std=c++20 "${native_warnings[@]}" -fsyntax-only "$2"',
                "test", compiler, path))
        for result in results:
            self.assertNotEqual(result.returncode, 0)
            for warning in ("-Wshorten-64-to-32", "-Wcast-align", "-Warray-bounds", "-Wunsafe-buffer-usage", "-Wvla"):
                self.assertIn(warning, result.stderr)

    def test_jni_header_required(self) -> None:
        directory = self.base / "jni"
        directory.mkdir()
        header = directory / "local_flowtv_player_Player.h"
        header.write_text("invalid declaration")
        result = self.execute(sys.executable, "-B", "scripts/quality.py", directory, "jni")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(header.name, result.stderr)

    def test_native_flags_required(self) -> None:
        script = self.project / "scripts/native-warnings.sh"
        self.assertTrue(script.is_file())
        script.write_text(script.read_text().replace("-Wconversion", ""))
        weakened = self.execute("bash", "-c", "cd mac && . ../scripts/mac-env.sh")
        self.assertNotEqual(weakened.returncode, 0)
        self.assertIn("native-warnings.sh", weakened.stderr)

    def test_go_diagnostics(self) -> None:
        command = ("bash", "scripts/lint.sh", OUT)
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stderr)
        peer = self.project / "tests/contracts/peer_test.go"
        with peer.open("a") as stream:
            stream.write("""
func ProbeError(f func() error) { f() }
func ProbeAssertion(e error) string { return e.(*url.Error).Op }
func ProbeNil() int { var p *int; return *p }
func ProbeShadow(n int) int { if n > 0 { n := n - 1; return n }; return n }
""")
        previous = self.execute("bash", "-ec",
            'cd mac; . ../scripts/mac-env.sh; cp ../tests/contracts/peer_test.go internal/offer/; '
            'go vet ./...; "$1/tools/bin/staticcheck" -tests ./...', "test", OUT)
        self.assertEqual(previous.returncode, 0, previous.stderr + previous.stdout)
        (self.project / "mac/internal/offer/peer_test.go").unlink()
        result = self.execute(*command)
        self.assertNotEqual(result.returncode, 0)
        for diagnostic in ("errcheck", "forcetypeassert", "nilness", "shadow"):
            self.assertIn(diagnostic, result.stdout + result.stderr)

    def test_go_configuration_required(self) -> None:
        config = self.project / "scripts/golangci.yml"
        self.assertTrue(config.is_file())
        config.write_text(config.read_text().replace("- nilness\n", ""))
        weakened = self.execute("bash", "scripts/lint.sh", OUT)
        self.assertNotEqual(weakened.returncode, 0)
        self.assertIn("golangci.yml", weakened.stderr)

    def test_go_typed_text(self) -> None:
        probe = self.project / "mac/internal/platform/invalid.go"
        probe.write_text('package platform\nfunc Misuse() string { return Text("paired_with", true) }\n')
        result = self.execute("bash", "-ec", "cd mac; . ../scripts/mac-env.sh; go build ./internal/platform")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Text", result.stderr)

    def test_go_dynamic_signature(self) -> None:
        probe = self.project / "mac/internal/platform/dynamic.go"
        for kind in ("any", "interface{}"):
            with self.subTest(kind=kind):
                probe.write_text(f'package platform\nfunc Dynamic(value {kind}) bool {{ return value != nil }}\n')
                result = self.execute("bash", "scripts/lint.sh", OUT)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("dynamic.go", result.stdout + result.stderr)

    def test_go_inferred_interface(self) -> None:
        probe = self.project / "mac/internal/platform/dynamic.go"
        probe.write_text('package platform\nimport "os"\nfunc Dynamic(info os.FileInfo) bool { value := info.Sys(); return value == nil }\n')
        result = self.execute("bash", "scripts/go-check.sh", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("dynamic.go", result.stdout + result.stderr)

    def test_go_analyzer_integrity(self) -> None:
        tool = OUT / "tools/bin/golangci-lint"
        self.assertTrue(tool.is_file())
        substitute = self.base / "tools/bin"
        substitute.mkdir(parents=True)
        (substitute / tool.name).write_bytes(b"partial")
        result = self.execute(sys.executable, "-B", "-Werror", "scripts/quality.py", self.base, "go")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("golangci-lint", result.stderr)

    def test_java_warning(self) -> None:
        source = self.project / "android/tests/Receive.java"
        with source.open("a") as stream:
            stream.write("\nclass Probe { java.util.List raw; }\n")
        result = self.execute("bash", "scripts/test-launch.sh", OUT)
        self.assertIn("[rawtypes]", result.stderr)
        self.assertNotEqual(result.returncode, 0)

    def test_java_nullness(self) -> None:
        source = self.project / "android/tests/Receive.java"
        original = source.read_text()
        command = ("bash", "scripts/test-launch.sh", OUT)
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stderr)
        source.write_text(original + """
class NullProbe {
    String value;
    int size() {
        String text = null;
        return text.length();
    }
}
""")
        result = self.execute(*command)
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("[initialization.field.uninitialized]", result.stderr)
        self.assertIn("[dereference.of.nullable]", result.stderr)
        self.assertNotIn("TestJavaReceiverWithRealTLS", result.stdout)

    def test_java_processor_required(self) -> None:
        script = self.project / "scripts/java-check.sh"
        self.assertTrue(script.is_file())
        script.write_text(script.read_text().replace("NullnessChecker", "OptionalChecker"))
        weakened = self.execute("bash", "scripts/test-launch.sh", OUT)
        self.assertNotEqual(weakened.returncode, 0)
        self.assertIn("java-check.sh", weakened.stderr)

    def test_java_corrupt_processor(self) -> None:
        cache = Path(self.env.get("FLOW_CACHE", OUT / "archives"))
        jars = list(cache.glob("checker-*.jar"))
        self.assertTrue(jars)
        for jar in jars:
            (self.base / jar.name).write_bytes(b"corrupt")
        self.env["FLOW_CACHE"] = str(self.base)
        result = self.execute("bash", "scripts/test-launch.sh", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("checker-", result.stderr)

    def test_child_warning(self) -> None:
        (self.project / "patches.py").write_text('import warnings\nwarnings.warn("probe")\n')
        from unittest.mock import patch
        with patch.dict(os.environ, self.env, clear=True):
            result = invoke(self.project)
        self.assertIn("UserWarning: probe", result.stderr)
        self.assertNotEqual(result.returncode, 0)

    def test_failed_producer(self) -> None:
        result = self.execute("bash", "-c", ". scripts/mac-env.sh; false | cat")
        self.assertEqual(result.returncode, 1)

    def test_dynamic_types(self) -> None:
        cases = (
            ("scripts", "from typing import Any\nvalue: Any = 1", "explicit-any"),
            ("tests", "import json\nvalue = json.loads('1')", "Expression has type"),
            ("android/tests", "import missing_external\ndef f(x: missing_external.Item) -> None: pass", "no-any-unimported"),
            ("mac/tests", "from typing import Any, Callable\ndef decorate(f: Callable[[], int]) -> Callable[[], Any]: return f\n@decorate\ndef get() -> int: return 1", "Type of decorated function contains type"),
            ("tests", "def read(flag: bool) -> int:\n    if flag: count = 1\n    return count", "possibly-undefined"),
            ("tests", "from typing import Literal\ndef parse(x: Literal[1, 2]) -> None:\n    match x:\n        case 1: pass", "exhaustive-match"),
            (".tools", "def hidden(x): return x", "no-untyped-def"),
        )
        for index, (folder, source, _) in enumerate(cases):
            path = self.project / folder / f"case_type_probe_{index}.py"
            path.parent.mkdir(exist_ok=True)
            path.write_text(source + "\n")
        result = self.execute("bash", "scripts/lint.sh", OUT)
        report = result.stdout + result.stderr
        self.assertNotEqual(result.returncode, 0)
        for index, (folder, _, diagnostic) in enumerate(cases):
            with self.subTest(folder=folder):
                self.assertTrue(any(f"{folder}/case_type_probe_{index}.py" in line and diagnostic in line
                                    for line in report.splitlines()), report)

    def test_dynamic_types_bypasses(self) -> None:
        probe = self.project / "tests/boundary_probe.py"
        command = ("bash", "scripts/lint.sh", OUT)
        safe = "import json\nraw: object = json.loads('1')\nif not isinstance(raw, int): raise ValueError\nvalue: int = raw\n"
        probe.write_text(safe)
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stdout + control.stderr)
        for defect in (
            "from typing import no_type_check\n@no_type_check\ndef f() -> int: return 'bad'",
            "import json, typing\nraw: object = json.loads('1')\nvalue = typing.cast(str, raw)",
            "from json import loads as parse\nvalue: str = parse('1')",
            "import json\nvalue: str = json.loads('1')",
            "from typing import *\n@no_type_check\ndef f() -> int: return 'bad'",
            "from typing import *\nraw: object = 3\nvalue = cast(str, raw)",
            "import json\nvalue: str = json.JSONDecoder().decode('1')",
            "import json\nvalue: str = json.loads('1')\ndef read() -> None:\n    import pickle as json",
            "import json\ndecoder = json.JSONDecoder()\nvalue: str = decoder.decode('1')",
        ):
            with self.subTest(defect=defect):
                probe.write_text(defect + "\n")
                result = self.execute(*command)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("boundary_probe.py", result.stdout + result.stderr)

    def test_dynamic_types_settings(self) -> None:
        script = self.project / "scripts/python-check.sh"
        self.assertTrue(script.is_file())
        original = script.read_text()
        for option in ("--strict", "--disallow-any-unimported", "--disallow-any-expr",
                       "--disallow-any-explicit", "--disallow-any-decorated"):
            script.write_text(original.replace(option, ""))
            result = self.execute("bash", "scripts/lint.sh", OUT)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("python-check.sh", result.stderr)

    def test_dynamic_types_lock(self) -> None:
        pins = self.project / "dependencies.lock"
        pins.write_text(pins.read_text().replace('"sha256": "', '"sha256": 42, "original": "', 1))
        result = self.execute(sys.executable, "-B", "-c", "import sys; sys.path.insert(0,'scripts'); import inputs")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ValueError", result.stderr)

    def test_dynamic_types_bundle(self) -> None:
        import plistlib
        catalog = self.project / "locales/en.json"
        data = catalog.read_bytes()
        template = self.base / "template.plist"
        destination = self.base / "output.plist"
        for value in (42, ["app_name"]):
            catalog.write_bytes(data.replace(b'"Flow TV"', json.dumps(value).encode()))
            valid = {"CFBundleDisplayName": "{{app_name}}"}
            template.write_bytes(plistlib.dumps(valid))
            result = self.execute(sys.executable, "-B", "scripts/bundle_info.py", template, destination)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(destination.exists())
        catalog.write_bytes(data)
        invalid = {"CFBundleDisplayName": ["bad"]}
        template.write_bytes(plistlib.dumps(invalid))
        result = self.execute(sys.executable, "-B", "scripts/bundle_info.py", template, destination)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(destination.exists())

    def test_standalone_python(self) -> None:
        (self.project / "scripts/boundary_probe.py").write_text("value: int = 'bad'\n")
        for script in ("test-launch", "verify-packages"):
            with self.subTest(script=script):
                result = self.execute("bash", f"scripts/{script}.sh", OUT)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("boundary_probe.py", result.stderr + result.stdout)
                self.assertNotIn("TestJavaReceiverWithRealTLS", result.stdout)

    def test_standalone_go(self) -> None:
        substitute = self.base / "go"
        marker = self.base / "go.invoked"
        substitute.write_text('#!/bin/sh\ntouch "$0.invoked"\nexit 72\n')
        substitute.chmod(0o755)
        self.env["PATH"] = str(self.base) + os.pathsep + self.env["PATH"]
        result = self.execute("bash", "scripts/test-mac.sh", OUT)
        self.assertFalse(marker.exists())
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_command_integrity(self) -> None:
        for script, gate in (("lint", "python-check"), ("build-android", "java-check"),
                             ("test-launch", "python-check"), ("verify-packages", "python-check"),
                             ("test-mac", "go-check"), ("test-android", "java-check")):
            path = self.project / "scripts" / (script + ".sh")
            original = path.read_text()
            path.write_text(original.replace("bash scripts/" + gate + ".sh", "true"))
            with self.subTest(script=script):
                result = self.execute("bash", "-ec", '. scripts/host-env.sh "$1"', "test", OUT)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(path.name, result.stderr)
            path.write_text(original)

    def test_inline_python(self) -> None:
        probe = self.project / "tests/embedded.sh"
        probe.write_text("set -euo pipefail\npython3 -B -Werror -c 'value: str = 5'\n")
        result = self.execute("bash", "scripts/lint.sh", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("embedded.sh", result.stdout + result.stderr)

    def test_shell_inventory(self) -> None:
        (self.project / "tests/probe.sh").write_text("set -euo pipefail\nunused_probe=1\n")
        result = self.execute("bash", "scripts/lint.sh", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SC2034", result.stdout + result.stderr)

    def test_optional_shell_rules(self) -> None:
        probe = self.project / "tests/probe.sh"
        probe.write_text('set -euo pipefail\necho "$UNSET_PROBE"\n')
        result = self.execute("bash", "scripts/lint.sh", OUT)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SC2154", result.stdout + result.stderr)
        self.assertIn("SC2250", result.stdout + result.stderr)

    def test_static_analysis(self) -> None:
        sentinel = self.project / "tests/locales/test_stop.py"
        sentinel.write_text('raise RuntimeError("reached tests")\n')
        for path, defect, diagnostic in (
            ("tests/probe.py", 'count: int = "invalid"', "probe.py"),
            ("scripts/probe.sh", 'set -euo pipefail\nunused_probe=1', "SC2034"),
            ("mac/internal/offer/probe.go", 'package offer\nimport "fmt"\nfunc Probe(){fmt.Printf("%d", "x")}', "probe.go"),
            ("tests/contracts/peer_test.go", 'func Probe(x int) bool { return x == x }', "SA4000"),
        ):
            with self.subTest(path=path):
                target = self.project / path
                original = target.read_bytes() if target.exists() else b""
                target.write_bytes(original + b"\n" + defect.encode() + b"\n")
                result = self.execute("bash", "scripts/check.sh", OUT)
                self.assertIn(diagnostic, result.stdout + result.stderr)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn("reached tests", result.stdout + result.stderr)
                if original:
                    target.write_bytes(original)
                else:
                    target.unlink()

    def test_invalid_shader_with_matching_hash(self) -> None:
        release = self.base / "render/flow_shader.h"
        release.parent.mkdir()
        (self.base / "tools/bin").mkdir(parents=True)
        shutil.copy2(OUT / "tools/bin/glslang", self.base / "tools/bin/glslang")
        pins = self.project / "dependencies.lock"
        lock = parse_lock(pins.read_bytes())
        for version, body in (("310 es", "undefinedFunction();"), ("450", "")):
            with self.subTest(version=version):
                release.write_text('static const char* synthesis = R"SVP(#version ' + version +
                                   '\nvoid main(){' + body + '}\n)SVP";\n')
                lock["release"]["render/flow_shader.h"] = hashlib.sha256(release.read_bytes()).hexdigest()
                pins.write_text(json.dumps(lock))
                result = self.execute(sys.executable, "-B", "-Werror", "scripts/verify-engine.py", "release", self.base)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("GLSL", result.stderr)

    def test_clippy_distinguishes_insertions(self) -> None:
        module = OUT / "port/engine" / MODULE
        reference = (module / "reference.rs").read_text().splitlines()
        dispatch = next(i for i, line in enumerate(reference, 1) if "crate::gles::queue" in line)
        for file, line, reject in (("reference.rs", 1, False), ("reference.rs", dispatch, True),
                                   ("gles.rs", 5, True), ("lib.rs", 22, True)):
            with self.subTest(file=file, line=line):
                span = dict(file_name=str(MODULE / file), line_start=line, line_end=line, is_primary=True)
                message = dict(level="warning", rendered="probe", spans=[span])
                events = [dict(reason="compiler-message", message=message), dict(reason="build-finished", success=True)]
                result = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/rust_checks.py", OUT],
                                        input="".join(json.dumps(e) + "\n" for e in events),
                                        text=True, capture_output=True)
                self.assertEqual(result.returncode != 0, reject, result.stderr)
                self.assertEqual("probe" in result.stderr, reject)

    def test_rust_unsafe_body(self) -> None:
        port = self.base / "port"
        stock = OUT / "src/osvp"
        result = self.execute("bash", "scripts/transform.sh", stock, port)
        self.assertEqual(result.returncode, 0, result.stderr)
        generated = port / "engine" / MODULE
        target = generated / "gles.rs"
        original = target.read_text()
        changed = original.replace("if job.handle != frame as usize", "if job.handle == frame as usize")
        self.assertNotEqual(changed, original)
        target.write_text(changed)
        pins = self.project / "dependencies.lock"
        lock = parse_lock(pins.read_bytes())
        lock["generated"]["gles.rs"] = hashlib.sha256(target.read_bytes()).hexdigest()
        pins.write_text(json.dumps(lock))
        check = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/verify-engine.py",
            "generated", generated, stock / MODULE], cwd=port, capture_output=True, text=True)
        self.assertNotEqual(check.returncode, 0)
        self.assertIn("Rust unsafe review", check.stderr)

    def test_rust_edit_in_existing_unsafe_block(self) -> None:
        stock = OUT / "src/osvp"
        port = self.base / "port"
        replay = self.execute("bash", "scripts/transform.sh", stock, port)
        self.assertEqual(replay.returncode, 0, replay.stderr)
        generated = port / "engine" / MODULE
        path = generated / "reference.rs"
        lines = path.read_text().splitlines(keepends=True)
        selection = next(i for i, line in enumerate(lines) if line.strip() == "selected," and
                         "padded_output(" in lines[i - 1])
        changed = lines[selection].replace("selected", "other")
        self.assertNotEqual(changed, lines[selection])
        lines[selection] = changed
        path.write_text("".join(lines))
        pins = self.project / "dependencies.lock"
        lock = parse_lock(pins.read_bytes())
        lock["generated"]["reference.rs"] = hashlib.sha256(path.read_bytes()).hexdigest()
        pins.write_text(json.dumps(lock))
        result = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/verify-engine.py",
            "generated", generated, stock / MODULE], cwd=port, capture_output=True, text=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Rust unsafe review", result.stderr)

    def test_rust_lints(self) -> None:
        source = self.project / "tests/gles.rs"
        command = ("bash", "scripts/check-rust.sh", OUT, "host")
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stderr)
        original = source.read_text()
        for defect, diagnostic in (
            ("pub fn probe(x: u32) -> u32 { dbg!(x) }", "dbg_macro"),
            ("pub fn incomplete() { todo!() }", "todo"),
            ("pub fn narrow(x: u64) -> u8 { x as u8 }", "cast_possible_truncation"),
            ("#[allow(dead_code)]\nfn hidden() {}", "allow_attributes"),
            ("pub unsafe fn read(p: *const u8) -> u8 { *p }", "unsafe_op_in_unsafe_fn"),
            ("pub fn raw(p: &u8) -> u8 { unsafe { *std::ptr::from_ref(p) } }", "unsafe_code"),
        ):
            with self.subTest(diagnostic=diagnostic):
                source.write_text(original + "\n" + defect + "\n")
                result = self.execute(*command)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(diagnostic, result.stderr)
        source.write_text(original)
        script = self.project / "scripts/check-rust.sh"
        script.write_text(script.read_text().replace("clippy::pedantic", "clippy::all"))
        weakened = self.execute(*command)
        self.assertNotEqual(weakened.returncode, 0)
        self.assertIn("check-rust.sh", weakened.stderr)

    def test_modified_cargo_inputs(self) -> None:
        registry = self.base / "cargo/registry"
        for folder in ("cache", "src"):
            shutil.copytree(OUT / "cargo/registry" / folder, registry / folder)
        command = (sys.executable, "-B", "scripts/quality.py", self.base, "crates")
        control = self.execute(*command)
        self.assertEqual(control.returncode, 0, control.stderr)
        for path in (next(registry.glob("cache/*/*.crate")), next(registry.glob("src/*/*/src/lib.rs"))):
            with self.subTest(path=path.name):
                original = path.read_bytes()
                path.write_bytes(b"changed")
                result = self.execute(*command)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(path.name, result.stderr)
                path.write_bytes(original)

    def test_shadow_native_compiler(self) -> None:
        (self.base / "tools").symlink_to(OUT / "tools", target_is_directory=True)
        for name in ("cargo", "rustc", "clang++"):
            with self.subTest(tool=name):
                binary = self.base / name
                binary.write_bytes(b"wrong tool")
                binary.chmod(0o755)
                command = '. scripts/native-env.sh "$1"; export PATH="$1:$PATH"; python3 -B scripts/quality.py "$1" toolchain'
                result = self.execute("bash", "-ec", command, "test", self.base)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(name, result.stderr)
                binary.unlink()

    def test_rust_target(self) -> None:
        for folder in ("src", "cargo", "tools"):
            (self.base / folder).symlink_to(OUT / folder, target_is_directory=True)
        shutil.copytree(OUT / "port/engine", self.base / "port/engine")
        module = self.base / "port/engine" / MODULE / "lib.rs"
        with module.open("a") as stream:
            stream.write("\npub fn narrow(value: u64) -> u8 { value as u8 }\n")
        pins = self.project / "dependencies.lock"
        lock = parse_lock(pins.read_bytes())
        lock["generated"]["lib.rs"] = hashlib.sha256(module.read_bytes()).hexdigest()
        pins.write_text(json.dumps(lock))
        result = self.execute("bash", "scripts/check-rust.sh", self.base, "android")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("cast_possible_truncation", result.stderr)

    def test_rust_expansion(self) -> None:
        call = dict(file_name=str(MODULE / "gles.rs"), line_start=2, line_end=2, is_primary=False)
        generated = dict(file_name="macro.rs", line_start=1, line_end=1, is_primary=True, expansion={"span": call})
        message = dict(level="warning", rendered="macro failure", spans=[generated])
        events = [dict(reason="compiler-message", message=message), dict(reason="build-finished", success=True)]
        result = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/rust_checks.py", OUT],
                                input="".join(json.dumps(e) + "\n" for e in events), text=True, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("macro failure", result.stderr)

    def test_rust_malformed_events(self) -> None:
        finish = '{"reason":"build-finished","success":true}\n'
        for events in ('{"reason":"build-finished","success":"false"}\n', finish + finish,
                       '{"reason":["compiler-message"]}\n' + finish,
                       '{"reason":"compiler-message","message":{"level":["warning"],"spans":[]}}\n' + finish,
                       '{"reason":"compiler-message","message":{"level":"warning","code":{"code":3},"spans":[{"is_primary":true,"file_name":"stock.rs","line_start":1,"line_end":1}]}}\n' + finish,
                       '{"reason":"compiler-message","message":{"level":"warning","rendered":"bad","spans":[{"is_primary":false}]}}\n' + finish,
                       '{"reason":"compiler-message","message":{"level":"warning","spans":[]}}\n' + finish):
            with self.subTest(events=events):
                result = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/rust_checks.py", OUT],
                                        input=events, text=True, capture_output=True)
                self.assertNotEqual(result.returncode, 0)

    def test_unreviewed_rust(self) -> None:
        port = self.base / "port"
        stock = OUT / "src/osvp"
        result = self.execute("bash", "scripts/transform.sh", stock, port)
        self.assertEqual(result.returncode, 0, result.stderr)
        generated = port / "engine" / MODULE
        pins = self.project / "dependencies.lock"
        for file, expression in (("gles.rs", "Some(1).unwrap()"), ("reference.rs", "unsafe { 1 }"),
                                 ("lib.rs", "None::<i32>.unwrap()")):
            with self.subTest(file=file):
                target = generated / file
                original = target.read_bytes()
                target.write_bytes(original + f"\nfn probe() -> i32 {{ {expression} }}\n".encode())
                lock = parse_lock((ROOT / "dependencies.lock").read_bytes())
                lock["generated"][file] = hashlib.sha256(target.read_bytes()).hexdigest()
                pins.write_text(json.dumps(lock))
                result = subprocess.run([sys.executable, "-B", "-Werror", self.project / "scripts/verify-engine.py",
                                         "generated", generated, stock / MODULE], cwd=port, capture_output=True, text=True)
                target.write_bytes(original)
                self.assertIn("Rust", result.stderr)
                self.assertNotEqual(result.returncode, 0)


if __name__ == "__main__":
    unittest.main()
