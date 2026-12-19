from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parent


def generate_shader(source: Path) -> str:
    rows = (source / "gpu.rs").read_text().splitlines()
    shader = (ROOT / "synthesis.glsl").read_text()
    for number, start, end in [(1,2821,2821),(2,2823,2823),(11,2825,2825),(13,2827,2827),
                               (21,2829,2829),(22,2831,2834),(23,2846,2846)]:
        expression = "\n".join(rows[start-1:end]).split("=",1)[1].strip().removesuffix(";")
        expression = re.sub(r"(?<=\d)f\b", "", expression)
        expression = re.sub(r"\b[a-z]\.[a-z]+_[a-z]+\b", "sadBlend", expression)
        shader = shader.replace(f"@ALGO{number}@", expression)
    for name, line in [("LOW",2840),("HIGH",2844)]:
        shader = shader.replace(f"@{name}@", " " * 12 + "".join(rows[line-1].split()))
    pair = "".join(rows[2836].split()[1:])
    shader = shader.replace("@PAIR@", "vec3 " + pair)
    for key, index in [("MASK_Y", 2784), ("MASK_Z", 2785)]:
        test = "".join(rows[index-1].split("=", 1)[1].split()).removesuffix("f;")
        condition, limit = test.split(">")
        limit = limit.removeprefix("0")
        shader = shader.replace("@" + key + "@", condition + ">" + limit)
        shader = shader.replace("@LIMIT@", limit)
    if "@" in shader:
        raise ValueError("shader")
    return 'static const char* synthesis = R"SVP(' + shader + ')SVP";\n'


def dispatch(source: Path) -> str:
    rows = (source / "reference.rs").read_text().splitlines()
    pad = " " * 16
    invocation = rows[1268].split("=", 1)[1].strip()
    first = " ".join(line.strip() for line in rows[1269:1271])
    size = "".join(rows[1271].split())
    args = "".join(line.strip() for line in rows[1272:1275])
    config = "\n".join([" " * 12 + "let config = " + invocation, pad + first + " " + size,
                        pad + args.replace(",", ", ", 1) + "false,false,", " " * 12 + ")[0];"])
    phase_name, phase = rows[672].strip().removesuffix(";").split(" = ")
    transfer = rows[673].strip().replace(phase_name.split()[-1], phase).replace(", ", ",")
    timing = "\n".join([*("        " + row for row in rows[670:672]), pad + transfer,
                        pad + "return " + rows[674].strip() + ";"])
    template = (ROOT / "dispatch.rs").read_text()
    return "        " + template.replace("@CONFIG@", config).replace("@TIMING@", timing) + "\n"


if __name__ == "__main__":
    src, dest = map(Path, sys.argv[1:])
    (dest / "flow_shader.h").write_text(generate_shader(src))
    (dest / "dispatch").write_text(dispatch(src))
