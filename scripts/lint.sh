set -euo pipefail
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "$out"
python3 -B -Werror scripts/quality.py "$out"
"$out/tools/bin/shellcheck" --norc -s bash -S warning -x -P scripts scripts/*.sh opensvpflow/*.sh
PYTHONPATH="$out/tools/mypy" MYPYPATH=scripts:opensvpflow:tests:tests/device python3 -B -Werror -m mypy --strict --cache-dir "$out/mypy" .
bash scripts/go-check.sh "$out"
