set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
python3 -B -Werror scripts/inputs.py "$1"
python3 -B -Werror scripts/edits.py "$1" prepare
. scripts/native-env.sh "$1"
python3 -B -Werror "${root}/scripts/quality.py" "${out}" toolchain
cd "${out}/src/osvp"
cargo fetch --locked --target armv7-linux-androideabi
