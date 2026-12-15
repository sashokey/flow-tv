set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=$(python3 -B -Werror -c 'from pathlib import Path; import sys; print(Path(sys.argv[1]).resolve())' "$1")
case "$out/" in "$PWD/"*) exit 2 ;; esac
. scripts/host-env.sh "$out"
: "${ANDROID_JAR:?}" "${FLOW_STORE:?}" "${FLOW_PASSWORD:?}"
mkdir -p "$out"
python3 -B -Werror scripts/localize.py --out "$out"
dir=$(mktemp -d "$out/android.XXXXXXXX")
mkdir -p "$dir/classes" "$dir/dex" "$dir/generated"
cp -R android/res/. "$out/android/res/"
aapt2 compile --dir "$out/android/res" -o "$dir/res.zip"
aapt2 link -I "$ANDROID_JAR" --manifest android/AndroidManifest.xml --java "$dir/generated" -o "$dir/base.apk" "$dir/res.zip"
javac -Xlint:all -Werror --release 17 -g:none -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$dir/classes" \
    "$dir"/generated/local/flowtv/player/R.java android/src/local/flowtv/player/*.java
d8 --release --min-api 34 --lib "$ANDROID_JAR" --output "$dir/dex" "$dir"/classes/local/flowtv/player/*.class
bash scripts/link-player.sh "$out" "$dir/dex"
(cd "$dir/dex" && zip -q -X -r "$dir/base.apk" classes.dex lib assets)
zipalign -P 16 4 "$dir/base.apk" "$dir/aligned.apk"
apksigner sign --ks "$FLOW_STORE" --ks-key-alias flowtv --ks-pass "file:$FLOW_PASSWORD" \
    --v4-signing-enabled false --out "$out/FlowTV.apk" "$dir/aligned.apk"
apksigner verify --verbose "$out/FlowTV.apk"
