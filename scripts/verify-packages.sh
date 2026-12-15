set -eu
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "$out"
python3 -B tests/release/test_packages.py "$out"
python3 -B tests/release/test_translations.py "$out"
python3 -B mac/tests/test_bundle.py "$out"
python3 -B android/tests/package_test.py "$out"
codesign --verify --deep --strict --verbose=2 "$out/Flow TV.app"
apksigner verify --verbose --print-certs "$out/FlowTV.apk"
