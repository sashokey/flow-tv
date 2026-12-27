from pathlib import Path
import subprocess
import sys

from inputs import LOCK, ROOT, check

EDITS = (
    ("libavcodec/mediacodecdec_common.c", "scripts/decoder.sed"),
    ("libavformat/seek.c", "scripts/index.sed"),
)
SOURCE = "src/ffmpeg/"
OUTPUT = "native/ffmpeg/flow/"


def verify(out: Path) -> None:
    for source, patch in EDITS:
        check(ROOT / patch, LOCK["patchTools"][patch])
        original = SOURCE + source
        check(out / original, LOCK["materials"][original])
        target = OUTPUT + Path(source).name
        check(out / target, LOCK["patchOutputs"][target])


def prepare(out: Path) -> None:
    check(ROOT / "scripts/decoder.py", LOCK["patchTools"]["scripts/decoder.py"])
    release = SOURCE + "libavcodec/mediacodec.c"
    check(out / release, LOCK["materials"][release])
    for source, patch in EDITS:
        check(ROOT / patch, LOCK["patchTools"][patch])
        original = SOURCE + source
        check(out / original, LOCK["materials"][original])
    folder = out / OUTPUT
    folder.mkdir()
    for source, patch in EDITS:
        with (folder / Path(source).name).open("xb") as stream:
            subprocess.run(["/usr/bin/sed", "-E", "-f", ROOT / patch, out / SOURCE / source],
                           env={"LC_ALL": "C"}, stdout=stream, check=True)
    verify(out)


if __name__ == "__main__":
    folder = Path(sys.argv[1]).resolve()
    match sys.argv[2:]:
        case []:
            prepare(folder)
        case ["verify"]:
            verify(folder)
        case _:
            sys.exit("Unexpected decoder operation")
