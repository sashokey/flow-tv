from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import sys
import tarfile
from validation import array, read_json, record, text, toml

from inputs import ROOT, LOCK, check, engine_source
import decoder
import edits

FILES = {
    "osvp": ["LICENSE"],
    "openssl": ["LICENSE.txt"],
    "mpv": ["Copyright", "LICENSE.LGPL"],
    "ffmpeg": ["COPYING.LGPLv2.1", "COPYING.LGPLv3", "COPYING.GPLv3", "LICENSE.md"],
    "harfbuzz": ["COPYING", "COPYING.unicode"],
    "ass": ["COPYING"],
    "fribidi": ["COPYING"],
    "pkgconf": ["COPYING"],
    "freetype": ["LICENSE.TXT", "docs/FTL.TXT"],
    "placebo": ["LICENSE"],
    "vulkan": ["LICENSE.md", "LICENSES/Apache-2.0.txt", "LICENSES/MIT.txt"],
}


def copy_verified(src: Path, dest: Path, expected: str) -> None:
    check(src, expected)
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dest)
    check(dest, expected)


def material(out: Path, relative: str, dest: Path) -> None:
    copy_verified(out / relative, dest, LOCK["materials"][relative])


def runtime_files(out: Path, folder: Path, prefix: str) -> None:
    for path in LOCK["materials"]:
        if path.startswith(prefix):
            material(out, path, folder / path.removeprefix(prefix))


def mac(out: Path, resources: Path) -> None:
    runtime_files(out, resources / "notices/go", "host/go/")


def cargo(out: Path, notices: Path, relink: Path) -> None:
    lock = out / "src/osvp/Cargo.lock"
    check(lock, LOCK["cargo"])
    crates = array(toml(lock.read_text())["package"])
    checksums: dict[str, str] = {}
    for entry in crates:
        package = record(entry)
        if "checksum" in package:
            filename = text(package["name"]) + "-" + text(package["version"]) + ".crate"
            checksums[filename] = text(package["checksum"])
    files = sorted((out / "cargo/registry").glob("cache/*/*.crate"))
    if len(files) != len(LOCK["crates"]) or {p.name for p in files} != set(LOCK["crates"]):
        raise ValueError("crate inventory")
    for path in files:
        if checksums[path.name] != LOCK["crates"][path.name]:
            raise ValueError(path.name)
        copy_verified(path, relink / "crates" / path.name, checksums[path.name])
        with tarfile.open(relink / "crates" / path.name) as archive:
            crate_materials(archive, path.stem, notices / "rust" / path.stem, out)


def read_member(archive: tarfile.TarFile, member: tarfile.TarInfo | str) -> bytes:
    stream = archive.extractfile(member)
    if stream is None:
        raise ValueError(member)
    with stream:
        return stream.read()


def crate_materials(archive: tarfile.TarFile, stem: str, target: Path, out: Path) -> None:
    target.mkdir(parents=True)
    for member in archive:
        path = Path(member.name)
        if path.parent == Path(stem) and path.name.startswith(("LICENSE", "COPYING", "NOTICE")):
            if not member.isfile() or not member.size:
                raise ValueError(member.name)
            (target / path.name).write_bytes(read_member(archive, member))
    if not any(target.iterdir()):
        info = record(toml(read_member(archive, stem + "/Cargo.toml").decode())["package"])
        if "Apache-2.0" not in text(info["license"]).split(" OR "):
            raise ValueError(stem)
        material(out, "src/osvp/LICENSE", target / "LICENSE")


def verified_text(out: Path, path: str) -> str:
    check(out / path, LOCK["materials"][path])
    return (out / path).read_text()


def freetype_credit(out: Path) -> str:
    readme = verified_text(out, "src/freetype/README")
    years = re.search(r"\b\d{4}-(\d{4}) by\b", readme)
    terms = verified_text(out, "src/freetype/docs/FTL.TXT")
    example = re.search(r'"""([^"]*<year>[^"]*)"""', terms)
    if not years or not example:
        raise ValueError("freetype")
    template = terms[example.start(1):example.end(1)]
    year = readme[years.start(1):years.end(1)]
    return " ".join(template.replace("<year>", year).split())


def write_summary(out: Path, folder: Path) -> None:
    project = record(toml(verified_text(out, "src/osvp/pyproject.toml"))["project"])
    sources = {key: LOCK["archives"][key] for key in [*LOCK["sources"], "glad"]}
    (folder / "sources.json").write_text(json.dumps(sources, indent=2) + "\n")
    authors = [text(record(author)["name"]) for author in array(project["authors"])]
    lines = [" | ".join([text(project["name"]), *authors, text(project["license"])]), freetype_credit(out)]
    for name in sources:
        paths = sorted(p.relative_to(folder).as_posix() for p in (folder / name).rglob("*") if p.is_file())
        lines.append(" | ".join([name, sources[name]["url"], *paths]))
    (folder / "credits.txt").write_text("\n".join(lines) + "\n")


def write_changes(out: Path, notices: Path, relink: Path) -> None:
    product = text(record(read_json((ROOT / "locales/en.json").read_bytes()))["app_name"])
    revision = LOCK["archives"]["osvp"]["url"].rsplit("/", 1)[1]
    files = [(engine_source(name), out / "port/engine" / engine_source(name), LOCK["generated"][name])
             for name in LOCK["resolved_patches"]]
    files.append((Path("render/flow_shader.h"), out / "render/flow_shader.h", LOCK["release"]["render/flow_shader.h"]))
    records = []
    for path, source, digest in files:
        check(source, digest)
        before = LOCK["inputs"].get(path.name)
        if before:
            check(out / "src/osvp" / path, before)
        change = dict(by=product, path=path.as_posix(), revision=revision, before=before,
                      after=digest, operation="modified" if before else "added")
        records.append(change)
        marker = json.dumps(json.dumps(change, sort_keys=True))
        line = f"#![doc = {marker}]" if path.suffix == ".rs" else f"#define FLOWTV_SOURCE {marker}"
        target = relink / "modified" / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(line.encode() + b"\n" + source.read_bytes())
    for directory in (notices / "osvp", relink / "modified"):
        (directory / "CHANGES").write_text(json.dumps(records, indent=2) + "\n")


def decoder_materials(out: Path, notices: Path, relink: Path) -> None:
    decoder.verify(out)
    changes: list[dict[str, str]] = []
    for path, _ in decoder.EDITS:
        original = decoder.SOURCE + path
        output = decoder.OUTPUT + Path(path).name
        entry = dict(path=path, operation="modified", revision=LOCK["archives"]["ffmpeg"]["revision"],
                     before=LOCK["materials"][original], after=LOCK["patchOutputs"][output],
                     by=text(record(read_json((ROOT / "locales/en.json").read_bytes()))["app_name"]))
        changes.append(entry)
        target = relink / "modified/ffmpeg" / path
        target.parent.mkdir(parents=True)
        marker = json.dumps(json.dumps(entry, sort_keys=True))
        target.write_bytes(f"#define FLOWTV_SOURCE {marker}\n".encode() + (out / output).read_bytes())
    (notices / "ffmpeg/CHANGES").write_text(json.dumps(changes, indent=2) + "\n")


def dependency_materials(out: Path, notices: Path, relink: Path) -> None:
    edits.verify(out, True)
    material(out, "tools/python/glad2-2.0.8.dist-info/LICENSE", notices / "glad/LICENSE")
    changes: list[dict[str, str]] = []
    for relative, edit in edits.EDITS.items():
        name, path = relative.split("/", 1)
        if name in edits.PYTHON:
            continue
        row = LOCK["archives"][name]
        original = LOCK["materials"]["src/" + relative]
        after = LOCK["patchOutputs"]["adjusted/" + relative]
        entry = dict(dependency=name, path=path, before=original, after=after,
                     revision=row["revision"], operation="modified", by="Flow TV", patch=str(edits.script(edit)))
        changes.append(entry)
        target = relink / "modified/dependencies" / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        marker = json.dumps(json.dumps(entry, sort_keys=True))
        prefix = "#![doc = " + marker + "]" if target.suffix == ".rs" else "#define FLOWTV_SOURCE " + marker
        if target.suffix in (".py", ".build"):
            prefix = "# " + marker
        target.write_bytes(prefix.encode() + b"\n" + edits.destination(out, relative).read_bytes())
    summary = json.dumps(changes, indent=2) + "\n"
    (notices / "dependency-changes.json").write_text(summary)
    (relink / "modified/dependencies/CHANGES").write_text(summary)


def prepare(out: Path) -> None:
    notices, relink = out / "notices", out / "relink"
    if notices.exists() or relink.exists():
        raise ValueError("nonempty output")
    cache = Path(os.environ.get("FLOW_CACHE", out / "archives"))
    for name in LOCK["sources"]:
        row = LOCK["archives"][name]
        copy_verified(cache / row["file"], relink / "src" / row["file"], row["sha256"])
        for filename in FILES[name]:
            material(out, f"src/{name}/{filename}", notices / name / Path(filename).name)
    extra = "src/ms-use/COPYING"
    material(out, "src/harfbuzz/" + extra, notices / "harfbuzz" / extra)
    cargo(out, notices, relink)
    runtime_files(out, notices / "ndk", "tools/android-ndk-r30/")
    runtime_files(out, notices / "rust", "tools/share/doc/rust/")
    write_changes(out, notices, relink)
    decoder_materials(out, notices, relink)
    dependency_materials(out, notices, relink)
    write_summary(out, notices)
    for file in sorted((out / "prefix/lib").glob("*.a")):
        with file.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        copy_verified(file, relink / "static" / file.name, digest)
    shutil.copytree(notices, relink / "notices")
    for name in ("scripts", "opensvpflow", "android/native", "locales"):
        shutil.copytree(ROOT / name, relink / name)
    shutil.copyfile(ROOT / "dependencies.lock", relink / "dependencies.lock")


if __name__ == "__main__":
    output = Path(sys.argv[1]).resolve()
    if len(sys.argv) == 3:
        mac(output, Path(sys.argv[2]))
    else:
        prepare(output)
