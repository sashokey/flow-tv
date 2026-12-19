from pathlib import Path
import subprocess
import sys

from inputs import LOCK, ROOT, check

SOURCE = "src/ffmpeg/libavcodec/"
NAME = "mediacodecdec_common.c"
OUTPUT = "native/ffmpeg/flow/" + NAME
PATCH = "scripts/decoder.sed"


def verify(out: Path) -> None:
    check(out / OUTPUT, LOCK["patchOutputs"][OUTPUT])


def prepare(out: Path) -> None:
    for name in (PATCH, "scripts/decoder.py"):
        check(ROOT / name, LOCK["patchTools"][name])
    for name in (NAME, "mediacodec.c"):
        check(out / SOURCE / name, LOCK["materials"][SOURCE + name])
    target = out / OUTPUT
    target.parent.mkdir()
    with target.open("xb") as stream:
        subprocess.run(["/usr/bin/sed", "-E", "-f", ROOT / PATCH, out / SOURCE / NAME],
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
