from pathlib import Path
import sys
from generate import generate_shader

folder = Path(sys.argv[1])
rows = generate_shader(folder / "src/osvp/crates/svpflow2/src").splitlines()
def part(start: int, end: int) -> list[str]:
    return rows[start-1:end]

lines = (part(1,7) + part(11,11) + part(13,16) + part(19,24) +
         part(34,37) + part(39,39) + part(44,46) + part(49,62) +
         [next(line for line in rows if "vec3 a23=" in line).replace("vec3 a23=", "result=")] +
         rows[-6:])
body = "\n".join(lines).replace("algorithm==23 && ", "") + "\n"
dest = folder / "render"
dest.mkdir(exist_ok=True)
(dest / "flow_shader.h").write_text(body)
