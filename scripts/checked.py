from concurrent.futures import ThreadPoolExecutor
from typing import IO
import re
import subprocess
import sys

WARNING = re.compile(rb"\b(?:[a-z]*warning(?:\[[^]]+\])?\s*:|[0-9]+ warnings? generated\.)", re.I)
COLOR = re.compile(rb"\x1b\[[0-9;]*m")


def forward(source: IO[bytes], descriptor: int) -> bool:
    warned = False
    with open(descriptor, "wb", closefd=False) as output:
        for line in source:
            output.write(line)
            output.flush()
            if WARNING.search(COLOR.sub(b"", line)):
                warned = True
    return warned


def checked(command: list[str]) -> int:
    with (subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as child,
          ThreadPoolExecutor(max_workers=2) as reader):
        if child.stdout is None or child.stderr is None:
            raise RuntimeError("Missing build output")
        normal = reader.submit(forward, child.stdout, 1)
        errors = reader.submit(forward, child.stderr, 2)
        stdout_warned = normal.result()
        stderr_warned = errors.result()
        status = child.wait()
    return status or int(stdout_warned or stderr_warned)


if __name__ == "__main__":
    sys.exit(checked(sys.argv[1:]))
