set -euo pipefail
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
python3 -B -Werror scripts/quality.py "${out}"
PYTHONPATH="${out}/tools/mypy" MYPYPATH=scripts:opensvpflow:tests:tests/device \
    python3 -B -Werror scripts/python_policy.py "${out}" --config-file= --no-site-packages \
    --strict --disallow-any-expr --disallow-any-explicit --disallow-any-decorated \
    --disallow-any-unimported --disallow-any-generics --disallow-subclassing-any \
    --warn-unreachable --strict-equality-for-none --strict-bytes --warn-incomplete-stub \
    --enable-error-code=possibly-undefined --enable-error-code=redundant-expr \
    --enable-error-code=truthy-bool --enable-error-code=truthy-iterable \
    --enable-error-code=ignore-without-code --enable-error-code=unused-awaitable \
    --enable-error-code=redundant-self --enable-error-code=unused-ignore \
    --enable-error-code=explicit-override --enable-error-code=unimported-reveal \
    --enable-error-code=mutable-override --enable-error-code=exhaustive-match \
    --enable-error-code=deprecated
