set -eu
cd "$(dirname "$0")/.."
python3 -B scripts/inputs.py "$1"
. scripts/native-env.sh "$1"
cd "$out/src/osvp"
cargo fetch --locked --target armv7-linux-androideabi
