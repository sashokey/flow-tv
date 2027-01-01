set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/lint.sh "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror -m unittest discover -s tests/locales -p 'test_*.py'
python3 -B -Werror scripts/checked.py python3 -B -Werror tests/release/test_contents.py
python3 -B -Werror scripts/checked.py bash scripts/test-mac.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/test-android.sh "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror tests/release/test_translations.py "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror tests/device/test_evidence.py
python3 -B -Werror scripts/checked.py python3 -B -Werror tests/test_strict.py "${out}"
