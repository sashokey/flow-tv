from pathlib import Path
import hashlib
import json
import struct
import sys
from collections.abc import Iterator
from typing import TypedDict


class Provenance(TypedDict):
    apk: str
    sender: str
    source: str
    id: str
    generation: int


class Measurement(Provenance):
    observed: list[int]
    counters: dict[str, int]
    display: list[list[int]]
    pairs: list[list[int]]
    pixels: list[list[int]]
    case: str


def validate(run: Measurement, expected: list[int], digest: str, provenance: Provenance) -> dict[str, float]:
    for key in ("apk", "sender", "source", "generation", "id"):
        if key not in provenance or run.get(key) != provenance[key]:
            raise ValueError(key)
    for name in ("apk", "sender", "source"):
        if len(provenance[name]) != 64 or len(bytes.fromhex(provenance[name])) != 32:
            raise ValueError(name)
    if type(run["generation"]) is not int or run["generation"] <= 0:
        raise ValueError("generation")
    pts = run["observed"]
    if pts != expected or len(pts) != 605:
        raise ValueError("source")
    if hashlib.sha256(struct.pack("<605q",*pts)).hexdigest() != digest:
        raise ValueError("digest")
    counters = run["counters"]
    for field in ("decoder","vo","pending","unknown","invalid","missed"):
        if type(counters.get(field)) is not int or counters[field] != 0:
            raise ValueError(field)
    frames = run["display"]
    if len(frames) != 2 * len(pts) - 1:
        raise ValueError("count")
    pairs = run.get("pairs",[])
    if len(pairs) != len(frames):
        raise ValueError("pair count")
    last = -1
    for i, (timestamp,algorithm,phase) in enumerate(frames):
        if pairs[i] != [provenance["generation"],i//2,(i+1)//2]:
            raise ValueError("crossed or misplaced pair")
        expected_kind = (23,128) if i%2 else (0,0)
        if (algorithm,phase) != expected_kind or timestamp <= last:
            raise ValueError("order")
        last = timestamp
    seconds = (last-frames[0][0])/1e9
    return dict(seconds=seconds,originals=len(pts),midpoints=len(pts)-1,
                hz=(len(frames)-1)/seconds,displayed=len(frames))


def runs(folder: Path) -> Iterator[Measurement]:
    files = sorted(folder.glob("*.run.json"))
    if not files: raise ValueError("no measurements")
    for path in files:
        yield json.loads(path.read_text())


if __name__=="__main__":
    folder = Path(sys.argv[1])
    for run in runs(folder):
        source = json.loads((folder/(run["case"]+".json")).read_text())
        expected = json.loads((folder/"runs.json").read_text())[run["id"]]
        if source["sha"] != expected["source"]: raise ValueError("original")
        print(run["id"],validate(run,source["pts"],source["digest"],expected))
