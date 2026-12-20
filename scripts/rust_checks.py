from difflib import SequenceMatcher
from hashlib import sha256
from pathlib import Path
import re
import sys
from io import TextIOBase
from collections.abc import Iterator, Mapping
from validation import record, is_array, read_json, text

from inputs import LOCK, ROOT, check, engine_source

MODULE = Path("crates/svpflow2/src")


def unsafe_regions(name: str, key: str) -> set[tuple[int, int]]:
    review = LOCK["unsafeReviews"].get(name)
    if not review:
        return set()
    result: set[tuple[int, int]] = set()
    for pair in review[key].split():
        start, end = pair.split("-")
        result.add((int(start), int(end)))
    return result


def reviewed_lines(stock: Path, generated: Path) -> dict[str, set[int]]:
    for name, digest in LOCK["inputs"].items():
        check(stock.parents[2] / engine_source(name), digest)
    if (stock / "gles.rs").exists():
        raise ValueError("unexpected upstream GLES module")
    owned: dict[str, set[int]] = {}
    for path in LOCK["editor"]["editable"]:
        name = Path(path).name
        source = engine_source(name)
        if source != Path(path):
            raise ValueError(f"Invalid engine source: {path}")
        changed = generated.parents[2] / source
        check(changed, LOCK["generated"][name])
        original = stock.parents[2] / source
        before = original.read_text().splitlines() if original.exists() else []
        after = changed.read_text().splitlines()
        regions = unsafe_regions(name, "stock")
        lines: set[int] = set()
        reviewed: list[str] = []
        diff = SequenceMatcher(None, before, after, autojunk=False)
        for kind, left, right, start, end in diff.get_opcodes():
            if kind == "equal":
                continue
            lines.update(range(start + 1, end + 1))
            block = "\n".join(after[start:end])
            if re.search(r"\b(?:unwrap|expect)\s*\(", block):
                raise ValueError(f"Rust panic path in {name}:{start + 1}")
            if not before or re.search(r"\bunsafe\b", block) or any(
                    left < last and max(left + 1, right) >= first for first, last in regions):
                reviewed.append(f"{left}:{right}:{block}")
        owned[path] = lines
        if reviewed or name in LOCK["unsafeReviews"]:
            digest = sha256("\n".join(reviewed).encode()).hexdigest()
            review = LOCK["unsafeReviews"].get(name)
            if not reviewed or not review or not review.get("reason", "").strip() or review.get("sha256") != digest:
                raise ValueError(f"Rust unsafe review required for {name}")
    return owned


def location(value: object) -> tuple[str, int, int]:
    span = record(value)
    name, start, end = span["file_name"], span["line_start"], span["line_end"]
    if not isinstance(name, str) or type(start) is not int or type(end) is not int or not 1 <= start <= end:
        raise ValueError("Rust span")
    return name, start, end


def origins(value: object) -> Iterator[tuple[str, int, int]]:
    span = record(value)
    if type(span["is_primary"]) is not bool:
        raise ValueError("Rust primary span")
    if span["is_primary"]:
        yield location(span)
        while (expansion := span.get("expansion")) is not None:
            span = record(record(expansion)["span"])
            yield location(span)


def warning_owned(message: Mapping[str, object], owned: dict[str, set[int]], engine: Path, host: bool) -> bool:
    spans = message["spans"]
    if not is_array(spans):
        raise ValueError("Rust locations")
    code = message.get("code")
    lint = text(record(code)["code"]) if code is not None else None
    if not spans:
        return not (host and lint is None and re.fullmatch(r"\d+ warnings? emitted", str(message.get("message"))))
    seen_primary = False
    for span in spans:
        for name, start, end in origins(span):
            seen_primary = True
            path = Path(name)
            if path.is_absolute() and path.is_relative_to(engine):
                path = path.relative_to(engine)
            lines = owned.get(path.as_posix(), set())
            if lint == "unsafe_code":
                if lines and (start, end) in unsafe_regions(path.name, "spans"):
                    continue
            if lint == "clippy::fn_params_excessive_bools" and not host:
                end = start
            if host or any(start <= line <= end for line in lines):
                return True
    if not seen_primary:
        raise ValueError("Rust warning without primary span")
    return False


def diagnostics(out: Path, host: bool) -> None:
    engine = out / "port/engine"
    owned = reviewed_lines(out / "src/osvp" / MODULE, engine / MODULE)
    failed = False
    finished = False
    source: object = sys.stdin
    if not isinstance(source, TextIOBase):
        raise ValueError("Rust input stream")
    for line in source:
        event = record(read_json(line))
        if host:
            message = event
        else:
            if finished:
                raise ValueError("Rust output after build")
            reason = text(event["reason"])
            if reason == "build-finished":
                if event["success"] is not True:
                    sys.exit("Rust build failed")
                finished = True
                continue
            if reason != "compiler-message":
                continue
            message = record(event["message"])
        level = text(message["level"])
        if level == "warning":
            if not warning_owned(message, owned, engine, host):
                continue
        elif level not in ("error", "failure-note"):
            continue
        print(message.get("code"), message.get("rendered"), file=sys.stderr)
        failed = True
    if failed or not (finished or host):
        sys.exit("Rust analysis failed")


def verify(out: Path) -> None:
    for name in ("cargo-clippy", "clippy-driver"):
        check(out / "tools/bin" / name, LOCK["analyzers"][name])
    for path in ("scripts/check-rust.sh", "scripts/rust_checks.py"):
        check(ROOT / path, LOCK["patchTools"][path])
    reviewed_lines(out / "src/osvp" / MODULE, out / "port/engine" / MODULE)


if __name__ == "__main__":
    output = Path(sys.argv[1])
    if sys.argv[2:] == ["verify"]:
        verify(output)
    else:
        diagnostics(output, sys.argv[2:] == ["host"])
