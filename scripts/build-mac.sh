set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
: "${FLOW_MAC_STORE:?}" "${FLOW_MAC_PASSWORD:?}"
. scripts/native-warnings.sh
out=$(python3 -B -Werror scripts/quality.py "$1" resolve)
if [[ "${out}/" == "${PWD}/"* ]]; then exit 2; fi
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
bash scripts/go-check.sh "${out}"
python3 -B -Werror scripts/localize.py --out "${out}"
app="${out}/Flow TV.app"
mkdir -p "${app}/Contents/MacOS" "${app}/Contents/Resources"
python3 -B -Werror scripts/notices.py "${out}" "${app}/Contents/Resources"
cp -R "${out}"/mac/app/*.lproj "${app}/Contents/Resources/"
python3 -B -Werror scripts/bundle_info.py mac/Info.plist "${app}/Contents/Info.plist"
art=$(mktemp -d "${out}/icon.XXXXXXXX")
mkdir "${art}/FlowTV.iconset"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework AppKit mac/AppIcon.m -o "${art}/render"
"${art}/render" "${art}/FlowTV.iconset"
/usr/bin/iconutil -c icns -o "${app}/Contents/Resources/FlowTV.icns" "${art}/FlowTV.iconset"
(
    cd mac
    . ../scripts/mac-env.sh
    go build -trimpath -buildvcs=false -ldflags="-s -w" -o "${app}/Contents/MacOS/FlowTV" ./cmd/flow
)
action="${app}/Contents/PlugIns/Play.appex"
python3 -B -Werror scripts/localize.py --out "${out}"
mkdir -p "${action}/Contents/MacOS" "${action}/Contents/Resources"
cp -R "${out}"/mac/action/*.lproj "${action}/Contents/Resources/"
xcrun actool mac/QuickAction/Assets.xcassets --compile "${action}/Contents/Resources" \
    --platform macosx --minimum-deployment-target 27.0 --target-device mac --warnings --errors
python3 -B -Werror scripts/bundle_info.py mac/QuickAction/Info.plist "${action}/Contents/Info.plist"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -O2 -fobjc-arc -fapplication-extension -framework AppKit -framework Foundation -framework UniformTypeIdentifiers \
    -Wl,-e,_NSExtensionMain mac/QuickAction/Action.m -o "${action}/Contents/MacOS/Play"
sign_local() {
    rcodesign sign --timestamp-url none --code-signature-flags runtime --p12-file "${FLOW_MAC_STORE}" \
        --p12-password-file "${FLOW_MAC_PASSWORD}" "$@"
}
sign_local --entitlements-xml-file mac/QuickAction/Play.entitlements "${action}"
sign_local --exclude '**' "${app}"
codesign --verify --deep --strict --verbose=2 "${app}"
