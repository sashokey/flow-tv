set -euo pipefail
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
python3 -B -Werror scripts/quality.py "${out}"
PYTHONPATH="${out}/tools/mypy" MYPYPATH=scripts:opensvpflow:tests:tests/device \
    python3 -B -Werror scripts/python_policy.py "${out}" --config-file= --no-site-packages \
    --strict --disallow-any-expr --disallow-any-explicit --disallow-any-decorated \
    --disallow-any-unimported --disallow-any-generics --disallow-subclassing-any \
    --warn-unreachable --strict-equality-for-none
