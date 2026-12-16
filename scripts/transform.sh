set -euo pipefail
export PYTHONWARNINGS=error
root=$(cd "$(dirname "$0")/.." && pwd)
src=$(cd "$1" && pwd)
mkdir "$2"
dest=$(cd "$2" && pwd)
project="${root}/opensvpflow"
module=crates/svpflow2/src
python3 -B -Werror "${root}/scripts/verify-engine.py" inputs "${src}/${module}"
cp -R "${src}" "${dest}/engine"
cd "${dest}"
bash "${project}/shader.sh" "${src}/${module}" "${dest}"
python3 -B -Werror "${root}/scripts/patch_project.py" "${src}"
python3 -B -Werror "${root}/scripts/verify-engine.py" generated "${dest}/engine/${module}" "${src}/${module}"
