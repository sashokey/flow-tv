from difflib import SequenceMatcher
from hashlib import sha256
import json
from pathlib import Path
import re
import sys
from typing import TypedDict

from inputs import LOCK, check

MODULE = Path("crates/svpflow2/src")


def additions(stock: Path, generated: Path) -> dict[int, str]:
    before = stock.read_text().splitlines() if stock.exists() else []
    after = generated.read_text().splitlines()
    diff = SequenceMatcher(None, before, after, autojunk=False)
    return {i + 1: after[i] for kind, _, _, start, end in diff.get_opcodes()
            if kind != "equal" for i in range(start, end)}


def reviewed_lines(stock: Path, generated: Path) -> dict[str, set[int]]:
    for name, digest in LOCK["inputs"].items():
        check(stock / name, digest)
    if (stock / "gles.rs").exists():
        raise ValueError("unexpected upstream GLES module")
    owned: dict[str, set[int]] = {}
    for path in LOCK["editor"]["editable"]:
        name = Path(path).name
        check(generated / name, LOCK["generated"][name])
        lines = additions(stock / name, generated / name)
        owned[path] = set(lines)
        unsafe = []
        for number, line in lines.items():
            if re.search(r"\b(?:unwrap|expect)\s*\(", line):
                raise ValueError(f"Rust panic path in {name}:{number}")
            if re.search(r"\bunsafe\b", line):
                unsafe.append(line)
        if unsafe or name in LOCK["unsafeReviews"]:
            digest = sha256("\n".join(unsafe).encode()).hexdigest()
            if LOCK["unsafeReviews"].get(name, {}).get("sha256") != digest:
                raise ValueError(f"Rust unsafe review required for {name}")
    return owned


class Span(TypedDict):
    file_name: str
    line_start: int
    line_end: int
    is_primary: bool


def overlaps(span: Span, owned: dict[str, set[int]]) -> bool:
    lines = owned.get(span["file_name"], set())
    return span["is_primary"] and not lines.isdisjoint(range(span["line_start"], span["line_end"] + 1))


def diagnostics(out: Path) -> None:
    owned = reviewed_lines(out / "src/osvp" / MODULE, out / "port/engine" / MODULE)
    failed = False
    finished = False
    for line in sys.stdin:
        event = json.loads(line)
        if event["reason"] == "build-finished":
            finished = event["success"]
        if event["reason"] != "compiler-message":
            continue
        message = event["message"]
        if message["level"] == "warning":
            if not any(overlaps(s, owned) for s in message["spans"]):
                continue
        elif message["level"] != "error":
            continue
        print(message["rendered"], file=sys.stderr)
        failed = True
    if failed or not finished:
        sys.exit("Rust analysis failed")


if __name__ == "__main__":
    diagnostics(Path(sys.argv[1]))
