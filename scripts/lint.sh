set -euo pipefail
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
bash scripts/go-check.sh "${out}"
