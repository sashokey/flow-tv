set -eu
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "$out"
python3 -B -m unittest discover -s tests/locales -p 'test_*.py'
python3 -B tests/release/test_contents.py
bash scripts/test-mac.sh "$out"
bash scripts/test-android.sh "$out"
python3 -B tests/release/test_translations.py "$out"
python3 -B tests/device/test_evidence.py
