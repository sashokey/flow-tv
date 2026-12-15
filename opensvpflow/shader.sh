set -eu
python3 -B "$(dirname "$0")/generate.py" "$1" "$2"
