from pathlib import Path
import sys

from verify_timeline import Measurement, runs


def validate(run: Measurement) -> dict[str, int]:
    pixels = run["pixels"]
    if len(pixels) != 604: raise ValueError("proof count")
    strong = 0
    for changed,distinct,outside in pixels:
        if any(type(n) is not int or n < 0 for n in (changed,distinct,outside)):
            raise ValueError("pixel count")
        strong += changed >= 9 and distinct >= 9 and outside >= 4
    return dict(strong=strong,weak=len(pixels)-strong)


if __name__=="__main__":
    for run in runs(Path(sys.argv[1])):
        print(run["id"],validate(run))
