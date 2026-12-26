set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
out=${1:-${ANDROID_JAR%/host/*}}
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
bash scripts/go-check.sh "${out}"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
(cd mac && FLOW_FIXTURE="${temp}/fixture" go test -race ./internal/offer -count=1)
(cd mac && FLOW_TRANSPORT="${temp}/fixture" go test -race ./internal/remote -run '^TestLaunchLengths$' -count=1)
cmp "${temp}/fixture" "${temp}/fixture.received"
python3 -B -Werror android/tests/entry_test.py
src=android/src/local/flowtv/player
bash scripts/java-check.sh "${out}" -d "${temp}" "${src}"/{LaunchLink,TrustStore,DurableTrust,Exchange,Enrollment,Entry,SourceSpec,StartReceipt,Lifetime,MediaQueue,RemoteRequest}.java android/tests/{LaunchLinkTest,DurableTrustTest,ExchangeTest,EntryTest,SourceSpecTest,StartReceiptTest,MetadataRequestTest,MediaQueueTest}.java
java -cp "${temp}" local.flowtv.player.SourceSpecTest "${temp}/fixture.metadata"
java -cp "${temp}" local.flowtv.player.DurableTrustTest "${temp}"
java -cp "${temp}" local.flowtv.player.EntryTest
java -cp "${temp}" local.flowtv.player.ExchangeTest
java -cp "${temp}" local.flowtv.player.StartReceiptTest
java -cp "${temp}" local.flowtv.player.MetadataRequestTest
java -cp "${temp}" local.flowtv.player.MediaQueueTest
java -cp "${temp}" local.flowtv.player.LaunchLinkTest "${temp}/fixture.received"
python3 -B -Werror tests/contracts/loopback.py "${temp}"
mkdir -p "${temp}/receiver"
bash scripts/java-check.sh "${out}" -d "${temp}/receiver" "${src}"/{LaunchLink,TrustStore,Enrollment,DurableTrust,SourceSpec,RemoteRequest,StartReceipt}.java "${temp}/Exchange.java" android/tests/Receive.java
(cd mac && FLOW_JVM_CLASSES="${temp}/receiver" go test -race -overlay="${temp}/peer.json" ./internal/offer -count=1 -run '^TestJavaReceiverWithRealTLS$' -v -timeout 25s)
