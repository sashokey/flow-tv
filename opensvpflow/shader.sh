set -euo pipefail
export PYTHONWARNINGS=error
python3 -B -Werror "$(dirname "$0")/generate.py" "$1" "$2"
