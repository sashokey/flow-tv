set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
out=$(cd "$1" && pwd)
. scripts/host-env.sh "$out"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
python3 -B -Werror scripts/quality.py "$out"
"$out/tools/bin/shellcheck" --norc -s bash -S warning -x -P scripts scripts/*.sh opensvpflow/*.sh
PYTHONPATH="$out/tools/mypy" MYPYPATH=scripts:opensvpflow:tests:tests/device python3 -B -Werror -m mypy --strict --cache-dir "$out/mypy" .
cp -R mac "$temp/mac"
cp tests/contracts/peer_test.go "$temp/mac/internal/offer/"
cd "$temp/mac"
. "$root/scripts/mac-env.sh"
go vet ./...
"$out/tools/bin/staticcheck" -tests ./...
