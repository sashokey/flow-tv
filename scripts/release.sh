set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
: "${FLOW_STORE:?}" "${FLOW_PASSWORD:?}" "${FLOW_MAC_STORE:?}" "${FLOW_MAC_PASSWORD:?}"
: "${FLOW_MAC_SHA256:?}" "${FLOW_ANDROID_SHA256:?}"
mkdir -p "$1"
out=$(cd "$1" && pwd)
if [[ "${out}/" == "${PWD}/"* ]]; then exit 2; fi
contents=$(ls -A "${out}")
if test -n "${contents}"; then exit 2; fi
python3 -B -Werror scripts/checked.py python3 -B -Werror scripts/host_tools.py "${out}"
. scripts/host-env.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/fetch.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/lint.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/build-engine.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/build-deps.sh "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror opensvpflow/render.py "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror scripts/verify-engine.py release "${out}"
python3 -B -Werror scripts/checked.py python3 -B -Werror scripts/notices.py "${out}"
cp patches.py "${out}/relink/"
cp -R patches "${out}/relink/"
python3 -B -Werror scripts/checked.py bash scripts/test-deps.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/build-android.sh "${out}"
python3 -B -Werror scripts/checked.py bash scripts/build-mac.sh "${out}"
