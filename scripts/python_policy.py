import ast
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import tokenize

UNSAFE_TYPING = {"cast", "no_type_check", "no_type_check_decorator"}
DECODERS = {"json", "plistlib", "tomllib"}


def qualified_names(node: ast.expr, aliases: dict[str, set[str]]) -> set[str]:
    if isinstance(node, ast.Name):
        return aliases.get(node.id, {node.id})
    if isinstance(node, ast.Attribute):
        return {parent + "." + node.attr for parent in qualified_names(node.value, aliases)}
    return set()


def imports(tree: ast.Module, path: Path) -> dict[str, set[str]]:
    aliases: dict[str, set[str]] = {}
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for name in node.names:
                aliases.setdefault(name.asname or name.name, set()).add(name.name)
        elif isinstance(node, ast.ImportFrom):
            for name in node.names:
                if name.name == "*":
                    raise ValueError(f"{path}:{node.lineno}: wildcard import")
                aliases.setdefault(name.asname or name.name, set()).add(f"{node.module}.{name.name}")
    return aliases


def check_boundaries(path: Path) -> ast.Module:
    with path.open("rb") as source:
        for token in tokenize.tokenize(source.readline):
            if token.type == tokenize.COMMENT and token.string[1:].strip().startswith(("mypy:", "type: ignore")):
                raise ValueError(f"{path}:{token.start[0]}: type checking directive")
    tree = ast.parse(path.read_bytes(), filename=str(path), type_comments=True)
    aliases = imports(tree, path)
    decoded = {node.value.func for node in ast.walk(tree)
               if isinstance(node, ast.AnnAssign) and isinstance(node.value, ast.Call)
               and isinstance(node.annotation, ast.Name) and node.annotation.id == "object"}
    for node in ast.walk(tree):
        if not isinstance(node, (ast.Name, ast.Attribute)):
            continue
        for name in qualified_names(node, aliases):
            module, _, member = name.rpartition(".")
            if module in {"typing", "typing_extensions"} and member in UNSAFE_TYPING:
                raise ValueError(f"{path}:{node.lineno}: {name} bypasses validation")
            if module in DECODERS and member in {"load", "loads"} and node not in decoded:
                raise ValueError(f"{path}:{node.lineno}: decode into object and validate")
    return tree


def check_inference(path: Path, tree: ast.Module, shadow: Path) -> bool:
    lines = path.read_bytes().splitlines(keepends=True)
    probes: list[tuple[int, int, str]] = []
    for node in ast.walk(tree):
        if not isinstance(node, (ast.Assign, ast.AnnAssign)) or not isinstance(node.value, ast.Call):
            continue
        if isinstance(node, ast.AnnAssign) and isinstance(node.annotation, ast.Name) and node.annotation.id == "object":
            continue
        probes.append((node.lineno - 1, node.col_offset, ast.unparse(node.value)))
    if not probes:
        return False
    for row, column, call in sorted(probes, reverse=True):
        source = lines[row]
        prefix = source[:column]
        separator = b"\n" + prefix if not prefix.strip() else b"; "
        lines[row] = prefix + f"type({call})".encode() + separator + source[column:]
    shadow.write_bytes(b"".join(lines))
    return True


def analyze(out: Path, flags: list[str]) -> None:
    files = sorted(path for path in Path().rglob("*") if ".git" not in path.parts and path.is_file())
    shell = [path for path in files if path.suffix == ".sh"]
    python = [path for path in files if path.suffix in {".py", ".pyi"}]
    subprocess.run([out / "tools/bin/shellcheck", "--norc", "-s", "bash", "-S", "style", "-o", "all",
                    "-x", "-P", "scripts", "--", *shell], check=True)
    for path in shell:
        if re.search(r"\bpython(?:3(?:\.\d+)?)?\s+[^\n]*?(?:-c\b|<<)", path.read_text()):
            raise ValueError(f"{path}: move inline Python to a checked file")
    command = [sys.executable, "-B", "-Werror", "-m", "mypy", *flags]
    subprocess.run([*command, "--cache-dir", out / "mypy", "--", *python], check=True)
    with tempfile.TemporaryDirectory() as work:
        options: list[str] = []
        for index, path in enumerate(python):
            shadow = Path(work) / f"{index}.py"
            if check_inference(path, check_boundaries(path), shadow):
                options.extend(("--shadow-file", str(path), str(shadow)))
        subprocess.run([*command, "--cache-dir", out / "inference", *options, "--", *python], check=True)


if __name__ == "__main__":
    analyze(Path(sys.argv[1]), sys.argv[2:])
