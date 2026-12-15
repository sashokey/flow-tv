from pathlib import Path
import json
import sys

root = Path(__file__).resolve().parents[2]
dest = Path(sys.argv[1]).resolve()
transport = root / "android/src/local/flowtv/player/Exchange.java"
source = transport.read_text()
routes = {
    "new InetSocketAddress(url.getHost(), url.getPort())": 'new InetSocketAddress("127.0.0.1",url.getPort())',
    "url.getAuthority()": '("127.0.0.1:" + url.getPort())',
}
for origin, replacement in routes.items():
    if source.count(origin) != 1:
        raise ValueError("socket adapter mismatch")
    source = source.replace(origin,replacement)
(dest/"Exchange.java").write_text(source)
mapping = {str(root/"mac/internal/offer/peer_test.go"): str(root/"tests/contracts/peer_test.go")}
overlay = {"Replace": mapping}
(dest/"peer.json").write_text(json.dumps(overlay))
