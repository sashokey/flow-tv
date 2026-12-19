from pathlib import Path
import hashlib
import struct
import sys
from collections.abc import Iterator
from typing import TypedDict


sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from validation import array, integer, read_json, record, text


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
    start = frames[0][0]
    source_period = (pts[-1] - pts[0]) // (len(pts) - 1)
    if source_period <= 0:
        raise ValueError("source cadence")
    for i, (timestamp,algorithm,phase) in enumerate(frames):
        if pairs[i] != [provenance["generation"],i//2,(i+1)//2]:
            raise ValueError("crossed or misplaced pair")
        expected_kind = (23,128) if i%2 else (0,0)
        if (algorithm,phase) != expected_kind or timestamp <= last:
            raise ValueError("order")
        planned = (pts[i//2] + pts[(i+1)//2]) // 2 - pts[0]
        if abs(timestamp - start - planned) > source_period:
            raise ValueError("display cadence")
        if i and timestamp - last > (pts[(i+1)//2] - pts[(i-1)//2] + source_period) // 2 + 1000000:
            raise ValueError("display cadence gap")
        last = timestamp
    seconds = (last-frames[0][0])/1e9
    return dict(seconds=seconds,originals=len(pts),midpoints=len(pts)-1,
                hz=(len(frames)-1)/seconds,displayed=len(frames))


def provenance(value: object) -> Provenance:
    fields = record(value)
    return Provenance(apk=text(fields["apk"]), sender=text(fields["sender"]), source=text(fields["source"]),
                      id=text(fields["id"]), generation=integer(fields["generation"]))


def integers(value: object) -> list[int]:
    return [integer(item) for item in array(value)]


def rows(value: object) -> list[list[int]]:
    return [integers(item) for item in array(value)]


def measurement(value: object) -> Measurement:
    fields = record(value)
    return Measurement(**provenance(fields), case=text(fields["case"]), observed=integers(fields["observed"]),
                       counters={k: integer(v) for k, v in record(fields["counters"]).items()},
                       display=rows(fields["display"]), pairs=rows(fields["pairs"]), pixels=rows(fields["pixels"]))


def runs(folder: Path) -> Iterator[Measurement]:
    files = sorted(folder.glob("*.run.json"))
    if not files: raise ValueError("no measurements")
    for path in files:
        yield measurement(read_json(path.read_bytes()))


if __name__=="__main__":
    folder = Path(sys.argv[1])
    for run in runs(folder):
        source = record(read_json((folder/(run["case"]+".json")).read_bytes()))
        expected = provenance(record(read_json((folder/"runs.json").read_bytes()))[run["id"]])
        if source["sha"] != expected["source"]: raise ValueError("original")
        print(run["id"],validate(run, integers(source["pts"]), text(source["digest"]), expected))
