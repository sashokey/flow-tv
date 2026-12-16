set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=$(cd "${1:-${OUT}}" && pwd)
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
bash scripts/go-check.sh "${out}"
. scripts/native-warnings.sh
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
(
    cd mac
    . ../scripts/mac-env.sh
    go test -race -count=1 ./...
)
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework AppKit -framework UniformTypeIdentifiers mac/tests/FinderActionTests.m -o "${temp}/finder-tests"
touch "${temp}/File with spaces.mkv"
"${temp}/finder-tests" "${temp}/File with spaces.mkv"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework AppKit -framework UniformTypeIdentifiers mac/tests/ProcessTests.m -o "${temp}/process-tests"
"${temp}/process-tests" sender
handoff=$("${temp}/process-tests" "${temp}/File with spaces.mkv")
test "${handoff}" = "last request"
cancellation=$("${temp}/process-tests" cancel)
test "${cancellation}" = "cancelled"
python3 -B -Werror mac/tests/test_bundle.py "${out}"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework Foundation mac/tests/ResourceTests.m -o "${temp}/resources"
app="${out}/Flow TV.app"
"${temp}/resources" "${app}" "${app}/Contents/PlugIns/Play.appex"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework AppKit mac/tests/AppIconTests.m -o "${temp}/icon-tests"
"${temp}/icon-tests" "${app}"
compile_native clang -Wimplicit-retain-self -Warc-repeated-use-of-weak -fobjc-arc -framework AppKit -framework UniformTypeIdentifiers mac/tests/FinderTypesTests.m -o "${temp}/finder-types"
"${temp}/finder-types" "${app}/Contents/PlugIns/Play.appex/Contents/Info.plist" "${temp}"
