from pathlib import Path
import hashlib
import json
import shutil
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from inputs import parse_lock

from test_patches import invoke
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from inputs import Lock


def require(value: object, message: object) -> None:
    if not value:
        raise AssertionError(message)


def project_files(path: Path) -> dict[Path, bytes]:
    return {f.relative_to(path): hashlib.sha256(f.read_bytes()).digest()
            for f in path.rglob("*") if f.is_file()}


def concurrent_edit(project: Path, work: Path, cache: Path) -> None:
    from unittest.mock import patch
    import patches
    import patch_project

    changed = next((project / "patches").rglob("*.sed"))
    original = changed.read_bytes()
    marker = project / "patches" / "new_item.sed"
    baseline = project_files(project)
    real = patch_project.replay

    def replay(root: Path, lock: Lock, archive: Path, base: Path) -> tuple[Path, Path]:
        result = real(root, lock, archive, base)
        if root != project:
            marker.write_bytes(b"concurrent addition\n")
            changed.write_bytes(original + b"concurrent edit\n")
        return result

    args = ["patches.py", "generate", "--work", str(work), "--cache", str(cache)]
    with patch.object(patches, "ROOT", project), patch.object(sys, "argv", args), \
            patch.object(patch_project, "replay", replay):
        try:
            patches.main()
        except ValueError as error:
            require("changed" in str(error), str(error))
        else:
            raise AssertionError("Generation overwrote concurrent edits")
    require(marker.read_bytes() == b"concurrent addition\n", "lost addition")
    require(changed.read_bytes() == original + b"concurrent edit\n", "lost concurrent edits")
    marker.unlink()
    changed.write_bytes(original)
    require(baseline == project_files(project), "partial update")


def check(root: Path, archive: Path, base: Path) -> None:
    project, work, cache = base / "project", base / "editable sources", base / "cache"
    project.mkdir()
    for part in ("patches.py", "dependencies.lock", "scripts", "patches", "opensvpflow"):
        path = root / part
        if path.is_dir():
            shutil.copytree(path, project / part)
        elif path.is_file():
            shutil.copyfile(path, project / part)
    cache.mkdir()
    pins = project / "dependencies.lock"
    lock = parse_lock(pins.read_bytes())
    version = lock["commit"] if "commit" in lock else lock["archives"]["osvp"]["url"].split("/")[-1]
    shutil.copyfile(archive, cache / (version + ".tar.gz"))

    def run(*cmd: str, ok: bool = True, folder: Path = work) -> str:
        result = invoke(project, *cmd, "--work", folder, "--cache", cache)
        require((result.returncode == 0) == ok, (cmd, result.stderr or result.stdout))
        return result.stdout + result.stderr

    run("prepare")
    name = "crates/svpflow2/src/reference.rs"
    target = work / "engine" / name
    original = target.read_bytes()
    require(bool(original), "missing patched engine")
    require("reference.rs" in run("diff", "--upstream"), "missing upstream diff")
    require("reference.rs" not in run("diff"), "dirty on prepare")
    added = b'\nconst TEST_PATCH: &str = "test & (~)";\n'
    target.write_bytes(original + added)
    require("TEST_PATCH" in run("diff"), "missing edit")
    require(name in run("status"), "status lost filename")
    run("prepare", ok=False)
    require(target.read_bytes() == original + added, "overwrote work")
    before = pins.read_bytes()
    pins.write_bytes(before + b" ")
    run("diff", ok=False)
    pins.write_bytes(before)
    print("prepare, source diff, status and stale workspace passed")
    baseline = project_files(project)
    concurrent_edit(project, work, cache)
    run("verify", ok=False)
    run("generate")
    run("verify")
    require(original + added == target.read_bytes(), "changed source during generation")
    require(project_files(project) != baseline, "no patch generated")
    second = base / "second workspace"
    run("prepare", folder=second)
    require(project_files(second / "engine") == project_files(work / "engine"), "fresh replay differs")
    generated = project_files(project)
    run("generate")
    require(generated == project_files(project), "no-op rewrote files")
    source = next(line for line in original.splitlines() if len(line.strip()) > 75 and
                  line in (work / "engine" / name).read_bytes() and
                  line not in b"".join(p.read_bytes() for p in (project / "patches").rglob("*.sed")))
    shader = work / "engine/crates/svpflow1/src/analyse/chain.cl"
    expression = next(line for line in shader.read_bytes().splitlines() if len(line.strip()) > 44)
    target.write_bytes(expression + b"\n" + source + b"\n" + original + added)
    run("generate")
    run("verify")
    for patch in (project / "patches").rglob("*.sed"):
        require(source.strip() not in patch.read_bytes(), "copied source literal")
        require(expression.strip() not in patch.read_bytes(), "copied OpenCL source")
    safe = project_files(project)
    target.write_bytes(original + b"\x00")
    run("generate", ok=False)
    require(safe == project_files(project), "bad input changed project")
    target.write_bytes(original + added)
    outside = base / "outside"
    outside.write_bytes(b"must remain unchanged\n")
    target.unlink()
    target.symlink_to(outside)
    run("generate", ok=False)
    require(project_files(project) == safe and outside.read_bytes() == b"must remain unchanged\n", "followed link")
    target.unlink()
    target.write_bytes(original)
    protected = next((project / "patches").rglob("*.sed"))
    protected.write_bytes(protected.read_bytes() + b"\n")
    broken = project_files(project)
    run("generate", ok=False)
    require(broken == project_files(project), "accepted altered patch")
    print("verified generation, repeatability, source protection and rejected edits")


def check_full_rebuild(root: Path, archive: Path, base: Path) -> None:
    sys.path.insert(0, str(root))
    sys.path.insert(0, str(root / "scripts"))
    import patches
    import patch_project

    lock = parse_lock((root / "dependencies.lock").read_bytes())
    config = lock["editor"]
    cache = base / "cache"
    cache.mkdir()
    cached = cache / (config["commit"] + ".tar.gz")
    shutil.copyfile(archive, cached)
    original, engine = patch_project.replay(root, lock, cached, base / "before")
    before = patches.sources(engine)
    stock = patch_project.inputs(original)
    draft = base / "draft"
    patches.stage(root, draft, config)
    refs = patches.References(stock)
    for name in sorted(config["editable"]):
        script = patches.make_patch(stock.get(name), before[name], refs)
        patch_project.record(draft, lock, name, script, patches.expand(script, stock), before[name])
    (draft / "dependencies.lock").write_text(json.dumps(lock, indent=2) + "\n")
    patches.check_literals(stock, patches.sources(draft / "patches"))
    _, after = patch_project.replay(draft, lock, cached, base / "after")
    require(patches.sources(after) == before, "full rebuild changed the engine")
    print(f"Regenerated all patches. Matched {len(before)} files.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        check_full_rebuild(Path(__file__).resolve().parents[1], Path(sys.argv[1]), Path(temp))
    with tempfile.TemporaryDirectory() as temp:
        check(Path(__file__).resolve().parents[1], Path(sys.argv[1]), Path(temp))
