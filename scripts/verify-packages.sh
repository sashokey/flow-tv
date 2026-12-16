set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
python3 -B -Werror tests/release/test_packages.py "${out}"
python3 -B -Werror tests/release/test_translations.py "${out}"
python3 -B -Werror mac/tests/test_bundle.py "${out}"
python3 -B -Werror android/tests/package_test.py "${out}"
codesign --verify --deep --strict --verbose=2 "${out}/Flow TV.app"
apksigner -J-enable-native-access=ALL-UNNAMED -J-illegal-native-access=deny verify --verbose --print-certs "${out}/FlowTV.apk"
