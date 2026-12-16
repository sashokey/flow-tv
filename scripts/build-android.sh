set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=$(python3 -B -Werror scripts/quality.py "$1" resolve)
if [[ "${out}/" == "${PWD}/"* ]]; then exit 2; fi
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
: "${ANDROID_JAR:?}" "${FLOW_STORE:?}" "${FLOW_PASSWORD:?}"
mkdir -p "${out}"
python3 -B -Werror scripts/localize.py --out "${out}"
dir=$(mktemp -d "${out}/android.XXXXXXXX")
mkdir -p "${dir}/classes" "${dir}/dex" "${dir}/generated"
cp -R android/res/. "${out}/android/res/"
aapt2 compile --dir "${out}/android/res" -o "${dir}/res.zip"
aapt2 link -I "${ANDROID_JAR}" --manifest android/AndroidManifest.xml --java "${dir}/generated" -o "${dir}/base.apk" "${dir}/res.zip"
bash scripts/java-check.sh "${out}" -h "${dir}/jni" -g:none -encoding UTF-8 -d "${dir}/classes" \
    "${dir}"/generated/local/flowtv/player/R.java android/src/local/flowtv/player/*.java
d8 --release --min-api 34 --lib "${ANDROID_JAR}" --output "${dir}/dex" "${dir}"/classes/local/flowtv/player/*.class
bash scripts/link-player.sh "${out}" "${dir}/dex" "${dir}/jni"
(cd "${dir}/dex" && zip -q -X -r "${dir}/base.apk" classes.dex lib assets)
zipalign -P 16 4 "${dir}/base.apk" "${dir}/aligned.apk"
apksigner -J-enable-native-access=ALL-UNNAMED -J-illegal-native-access=deny sign --ks "${FLOW_STORE}" --ks-key-alias flowtv --ks-pass "file:${FLOW_PASSWORD}" \
    --v4-signing-enabled false --out "${out}/FlowTV.apk" "${dir}/aligned.apk"
apksigner -J-enable-native-access=ALL-UNNAMED -J-illegal-native-access=deny verify --verbose "${out}/FlowTV.apk"
