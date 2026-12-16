set -euo pipefail
cd "$(dirname "$0")/.."
root=${PWD}
out=$(cd "$1" && pwd)
. scripts/host-env.sh "${out}"
python3 -B -Werror scripts/quality.py "${out}" go
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
cp -R mac "${temp}/mac"
cp tests/contracts/peer_test.go "${temp}/mac/internal/offer/"
cd "${temp}/mac"
. "${root}/scripts/mac-env.sh"
export GOLANGCI_LINT_CACHE="${out}/golangci-cache"
go vet ./...
"${out}/tools/bin/staticcheck" -tests ./...
go run ./cmd/checktypes
"${out}/tools/bin/golangci-lint" run --config "${root}/scripts/golangci.yml" --tests ./...
