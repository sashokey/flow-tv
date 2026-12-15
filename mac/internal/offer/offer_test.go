package offer

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"net/netip"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"
)

func signingKey(t *testing.T) *ecdsa.PrivateKey {
	t.Helper()
	k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		t.Fatal(e)
	}
	return k
}
func sample(t *testing.T) Launch {
	b, e := os.ReadFile("../../../tests/contracts/offer.json")
	if e != nil {
		t.Fatal(e)
	}
	var item struct {
		Host string
		Now  int64
	}
	if e = json.Unmarshal(b, &item); e != nil {
		t.Fatal(e)
	}
	l := Launch{Kind: Play, Endpoint: netip.MustParseAddrPort(item.Host), Expires: time.UnixMilli(item.Now + 30000)}
	rand.Read(l.Nonce[:])
	rand.Read(l.Session[:])
	rand.Read(l.Certificate[:])
	rand.Read(l.Recipient[:])
	return l
}
func TestSignedOffer(t *testing.T) {
	key := signingKey(t)
	l := sample(t)
	u, e := SignLaunch(l, key)
	if e != nil || len(u.String()) > 800 || !strings.HasPrefix(u.String(), "flowtv://play/v1?d=") {
		t.Fatal("invalid offer")
	}
	parts := strings.Split(u.RawQuery[2:], ".")
	if len(parts) != 2 {
		t.Fatal("wrong field count")
	}
	signature, e := base64.RawURLEncoding.DecodeString(parts[1])
	digest := sha256.Sum256([]byte("flowtv://play/v1?d=" + parts[0]))
	if e != nil || !ecdsa.VerifyASN1(&key.PublicKey, digest[:], signature) {
		t.Fatal("signature mismatch")
	}
	for _, endpoint := range []string{"8.8.8.8:443", "127.0.0.1:1433", "192.168.10.8:0", "[::1]:8080"} {
		bad := l
		bad.Endpoint = netip.MustParseAddrPort(endpoint)
		if _, e = SignLaunch(bad, key); e == nil {
			t.Fatal("unsafe endpoint")
		}
	}
	bad := l
	bad.Session = [16]byte{}
	if _, e = SignLaunch(bad, key); e == nil {
		t.Fatal("empty session")
	}
	if _, e = SignLaunch(l, nil); e == nil {
		t.Fatal("missing signer")
	}
}

func TestInterop(t *testing.T) {
	key := signingKey(t)
	original := sample(t)
	var out strings.Builder
	emit := func(name string, l Launch, k *ecdsa.PrivateKey) *url.URL {
		u, e := SignLaunch(l, k)
		if e != nil {
			t.Fatal(e)
		}
		out.WriteString(name + "=" + u.String() + "\n")
		return u
	}
	emit("play", original, key)
	changed := original
	rand.Read(changed.Recipient[:])
	emit("foreign", changed, key)
	changed = original
	rand.Read(changed.Certificate[:])
	emit("forged", changed, signingKey(t))
	changed = original
	changed.Kind = Enroll
	rand.Read(changed.Nonce[:])
	emit("enroll", changed, key)
	for _, name := range []string{"retry", "another", "later"} {
		next := changed
		rand.Read(next.Nonce[:])
		rand.Read(next.Session[:])
		if name == "later" {
			next.Expires = next.Expires.Add(29 * time.Second)
		}
		emit(name, next, key)
	}
	changed.Kind = Confirm
	rand.Read(changed.Nonce[:])
	receiver := make([]byte, 32)
	for i := range receiver {
		receiver[i] = byte(i + 1)
	}
	changed.Challenge = sha256.Sum256(receiver)
	mac := hmac.New(sha256.New, receiver)
	mac.Write(original.Session[:])
	out.WriteString("expected_proof=" + base64.RawURLEncoding.EncodeToString(mac.Sum(nil)) + "\n")
	confirmation := emit("confirm", changed, key)
	digest := sha256.Sum256([]byte(confirmation.String()))
	out.WriteString("ack=" + base64.RawURLEncoding.EncodeToString(digest[:]) + "\n")
	out.WriteString("challenge=" + base64.RawURLEncoding.EncodeToString(changed.Challenge[:]) + "\n")
	rand.Read(changed.Challenge[:])
	emit("wrong", changed, key)
	changed = original
	changed.Expires = changed.Expires.Add(-time.Minute)
	emit("expired", changed, key)
	if dest := os.Getenv("FLOW_FIXTURE"); dest != "" {
		if e := os.WriteFile(dest, []byte(out.String()), 0600); e != nil {
			t.Fatal(e)
		}
	}
}
