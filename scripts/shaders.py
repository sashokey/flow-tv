from pathlib import Path
import re
import subprocess

from inputs import LOCK, check


def compile_shader(out: Path, header: Path, *, assess: bool = False) -> None:
    match = re.fullmatch(r'static const char\* synthesis = R"SVP\((#version 310 es\n.*)\)SVP";\n',
                         header.read_text(), re.DOTALL)
    if not match:
        raise ValueError(f"Expected GLSL ES 310 fragment shader in {header}")
    validator = out / "tools/bin/glslang"
    check(validator, LOCK["analyzers"]["glslang"])
    options = ["-DASSESS=1"] if assess else []
    result = subprocess.run([validator, "--stdin", "-S", "frag", "-l", *options],
                            input=match[1], text=True, capture_output=True)
    report = result.stdout + result.stderr
    if result.returncode or "WARNING:" in report:
        raise ValueError(f"GLSL compilation failed for {header}: {report}")
