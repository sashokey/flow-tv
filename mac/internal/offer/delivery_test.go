package offer

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

func checkClose(t *testing.T, item io.Closer) {
	t.Helper()
	if err := item.Close(); err != nil {
		t.Error(err)
	}
}

func video(t *testing.T) (*os.File, []byte) {
	t.Helper()
	data := make([]byte, 700000)
	rand.Read(data)
	name := filepath.Join(t.TempDir(), "été — 試験 #1!.mkv")
	if e := os.WriteFile(name, data, 0600); e != nil {
		t.Fatal(e)
	}
	f, e := os.Open(name)
	if e != nil {
		t.Fatal(e)
	}
	return f, data
}
func fixture(t *testing.T, ctx context.Context, f *os.File) (*Session, *http.Client) {
	t.Helper()
	ip := netip.MustParseAddr("127.0.0.1")
	host, e := listen(ip, ip)
	if e != nil {
		t.Fatal(e)
	}
	rand.Read(host.receiver[:])
	session, e := serveFile(ctx, host, f, Window{})
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { checkClose(t, session) })
	roots := x509.NewCertPool()
	roots.AddCert(host.cert.Leaf)
	client := &http.Client{Timeout: 2 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots}}}
	t.Cleanup(client.CloseIdleConnections)
	return session, client
}

func checkRange(t *testing.T, c *http.Client, uri, tag string, from, to, status int, want []byte) {
	t.Helper()
	request, err := http.NewRequest("GET", uri, nil)
	if err != nil {
		t.Error(err)
		return
	}
	request.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", from, to))
	request.Header.Set("If-Match", tag)
	r, e := c.Do(request)
	if e != nil {
		t.Error("request failed")
		return
	}
	defer func() {
		if err := r.Body.Close(); err != nil {
			t.Error(err)
		}
	}()
	got, e := io.ReadAll(r.Body)
	if e != nil || r.StatusCode != status {
		t.Errorf("status %d want %d", r.StatusCode, status)
		return
	}
	if status != 206 {
		return
	}
	if r.Header.Get("ETag") != tag || r.Header.Get("Content-Range") != fmt.Sprintf("bytes %d-%d/%d", from, to, len(want)) || !bytes.Equal(got, want[from:to+1]) {
		t.Error("range mismatch")
	}
}
func TestRangeSession(t *testing.T) {
	f, data := video(t)
	session, c := fixture(t, context.Background(), f)
	base := session.base()
	select {
	case <-session.Opened():
		t.Fatal("false launch success")
	default:
	}
	denied, e := c.Get(base + "metadata")
	if e != nil || denied.StatusCode != 403 || denied.Header.Get("Flow-Title") != "" {
		t.Fatal("URI-only access")
	}
	if err := denied.Body.Close(); err != nil {
		t.Error(err)
	}
	denied, e = c.Post(base+"metadata", "application/octet-stream", bytes.NewReader(make([]byte, 32)))
	if e != nil || denied.StatusCode != 403 || denied.Header.Get("Flow-Title") != "" {
		t.Fatal("wrong receiver")
	}
	if err := denied.Body.Close(); err != nil {
		t.Error(err)
	}
	res, e := metadata(c, session)
	if e != nil {
		t.Fatal(e)
	}
	meta, e := io.ReadAll(res.Body)
	if err := res.Body.Close(); err != nil {
		t.Error(err)
	}
	if e != nil || res.StatusCode != 200 || len(meta) != 346 {
		t.Fatal("metadata mismatch")
	}
	if got := res.Header.Get("Flow-Title"); got != base64.RawURLEncoding.EncodeToString([]byte(filepath.Base(f.Name()))) {
		t.Fatal("metadata must include only the encoded filename")
	}
	version := sha256.Sum256(meta[49:])
	if !bytes.Equal(meta[17:49], version[:]) {
		t.Fatal("version does not bind the range token and sample hashes")
	}
	tag := `"` + hex.EncodeToString(version[:]) + `"`
	for i := 0; i < 6; i++ {
		start := 106 + i*40
		offset := binary.BigEndian.Uint64(meta[start : start+8])
		if offset > uint64(len(data)-65536) {
			t.Fatal("invalid sample range")
		}
		hash := sha256.Sum256(data[offset : offset+65536])
		if !bytes.Equal(hash[:], meta[start+8:start+40]) {
			t.Fatal("sample mismatch", i)
		}
	}
	if path := os.Getenv("FLOW_FIXTURE"); path != "" {
		if e = os.WriteFile(path+".metadata", meta, 0600); e != nil {
			t.Fatal(e)
		}
	}
	select {
	case <-session.Opened():
		t.Fatal("metadata is not playback")
	default:
	}
	uri := base + hex.EncodeToString(meta[74:106])
	ack, e := c.Post(uri+"/started", "application/octet-stream", nil)
	if e != nil || ack.StatusCode != 204 {
		t.Fatal("no playback acknowledgment")
	}
	if err := ack.Body.Close(); err != nil {
		t.Error(err)
	}
	select {
	case <-session.Opened():
	case <-time.After(time.Second):
		t.Fatal("no playback receipt")
	}
	var group sync.WaitGroup
	for _, positions := range [][2]int{{0, 0}, {699990, 699999}, {110, 400000}, {28, 399999}, {0, 65535}} {
		group.Add(1)
		go func() { defer group.Done(); checkRange(t, c, uri, tag, positions[0], positions[1], 206, data) }()
	}
	group.Wait()
	checkRange(t, c, uri, tag, len(data), len(data)+20, 416, nil)
	checkRange(t, c, uri, `"stale"`, 0, 30, 412, nil)
	checkRange(t, c, uri+"/wrong", tag, 0, 9, 404, nil)
	if e = os.Rename(f.Name(), f.Name()+".moved"); e != nil {
		t.Fatal(e)
	}
	if e = os.WriteFile(f.Name(), data, 0600); e != nil {
		t.Fatal(e)
	}
	checkRange(t, c, uri, tag, 0, 256, 412, nil)
}

func TestStartupTracksOnlyAuthorizedTraffic(t *testing.T) {
	f, data := video(t)
	session, client := fixture(t, context.Background(), f)
	base := session.base()
	check := func(requested bool, sent int64) {
		t.Helper()
		if got, n := session.Startup(); got != requested || n != sent {
			t.Fatalf("startup = %v, %d bytes, want %v, %d", got, n, requested, sent)
		}
	}
	check(false, 0)
	denied, err := client.Post(base+"metadata", "application/octet-stream", bytes.NewReader(make([]byte, 32)))
	if err != nil {
		t.Fatal(err)
	}
	if err = denied.Body.Close(); err != nil {
		t.Fatal(err)
	}
	check(false, 0)
	response, err := metadata(client, session)
	if err != nil {
		t.Fatal(err)
	}
	if err = response.Body.Close(); err != nil {
		t.Fatal(err)
	}
	check(true, 0)
	uri := base + hex.EncodeToString(session.source.token[:])
	checkRange(t, client, uri, `"old"`, 0, 15, 412, nil)
	checkRange(t, client, uri, session.source.etag(), len(data), len(data)+1, 416, nil)
	check(true, 0)
	checkRange(t, client, uri, session.source.etag(), 0, 65535, 206, data)
	checkRange(t, client, uri, session.source.etag(), 65536, 65551, 206, data)
	check(true, 65552)
	ack, err := client.Post(uri+"/started", "application/octet-stream", nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := ack.Body.Close(); err != nil {
		t.Fatal(err)
	}
	checkRange(t, client, uri, session.source.etag(), 10, 19, 206, data)
	check(true, 65552)
}

func TestMetadataBeforeInspection(t *testing.T) {
	f, _ := video(t)
	defer checkClose(t, f)
	initial, err := f.Stat()
	if err != nil {
		t.Fatal(err)
	}
	if err = os.Chmod(f.Name(), 0400); err != nil {
		t.Fatal(err)
	}
	if _, err = inspectSelected(context.Background(), f, Window{}, initial); err != nil {
		t.Fatal(err)
	}
}

func TestMetadataDuringPlayback(t *testing.T) {
	f, data := video(t)
	session, client := fixture(t, context.Background(), f)
	uri := session.base() + session.resource[len(session.host.path()):]
	tag := session.source.etag()
	checkRange(t, client, uri, tag, 0, 65535, 206, data)
	if err := os.Chmod(f.Name(), 0640); err != nil {
		t.Fatal(err)
	}
	checkRange(t, client, uri, tag, 65536, 131071, 206, data)
	data[90000] ^= 1
	if err := os.WriteFile(f.Name(), data, 0600); err != nil {
		t.Fatal(err)
	}
	checkRange(t, client, uri, tag, 0, 65535, 412, nil)
}

func TestVersionIsScopedToOneOffer(t *testing.T) {
	f, data := video(t)
	defer checkClose(t, f)
	first, err := inspect(context.Background(), f, Window{})
	if err != nil {
		t.Fatal(err)
	}
	second, err := inspect(context.Background(), f, Window{})
	if err != nil || second.etag() == first.etag() {
		t.Fatal("reused a previous offer validator", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := inspect(ctx, f, Window{}); !errors.Is(err, context.Canceled) {
		t.Fatal("prepared a cancelled offer")
	}
	data[90000] ^= 1
	if err := os.WriteFile(f.Name(), data, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := first.ReadAt(make([]byte, 16), 0); !errors.Is(err, errSource) {
		t.Fatal("served a changed file outside the sample ranges")
	}
}
func TestForeignClient(t *testing.T) {
	f, _ := video(t)
	ip := netip.MustParseAddr("127.0.0.1")
	host, e := listen(ip, netip.MustParseAddr("127.0.0.2"))
	if e != nil {
		t.Fatal(e)
	}
	session, e := serveFile(context.Background(), host, f, Window{})
	if e != nil {
		t.Fatal(e)
	}
	defer checkClose(t, session)
	roots := x509.NewCertPool()
	roots.AddCert(host.cert.Leaf)
	c := &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots}}}
	checkRange(t, c, session.base()+"metadata", "", 0, 10, 403, nil)
}
func TestSessionLifetime(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	f, data := video(t)
	s, c := fixture(t, ctx, f)
	res, e := metadata(c, s)
	if e != nil {
		t.Fatal(e)
	}
	meta, readErr := io.ReadAll(res.Body)
	if readErr != nil || len(meta) != 346 {
		t.Fatal("invalid metadata")
	}
	if err := res.Body.Close(); err != nil {
		t.Error(err)
	}
	uri := s.base() + hex.EncodeToString(meta[74:106])
	tag := `"` + hex.EncodeToString(meta[17:49]) + `"`
	response, e := c.Post(uri+"/heartbeat", "application/octet-stream", nil)
	if e != nil || response.StatusCode != 204 {
		t.Fatal("heartbeat")
	}
	if err := response.Body.Close(); err != nil {
		t.Error(err)
	}
	checkRange(t, c, uri, tag, 540200, 560000, 206, data)
	cancel()
	select {
	case <-s.Done():
	case <-time.After(2 * time.Second):
		t.Fatal("did not revoke")
	}
	if _, err := f.Stat(); err == nil {
		t.Fatal("descriptor retained")
	}
	if r, err := c.Get(uri); err == nil {
		if err := r.Body.Close(); err != nil {
			t.Error(err)
		}
		t.Fatal("listener retained")
	}
	checkClose(t, s)
}
func TestBadWindow(t *testing.T) {
	f, _ := video(t)
	defer checkClose(t, f)
	for _, window := range []Window{{Start: 2, End: 1}, {Start: -1, End: 20}, {Offsets: [6]int64{2, 3, 4, 5, 6, 7}}} {
		if _, e := inspect(context.Background(), f, window); e == nil {
			t.Fatal("invalid bounds")
		}
	}
}
func TestChangedDuringConnection(t *testing.T) {
	f, data := video(t)
	defer checkClose(t, f)
	initial, err := f.Stat()
	if err != nil {
		t.Fatal(err)
	}
	data[0] ^= 1
	if err = os.WriteFile(f.Name(), data, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err = inspectSelected(context.Background(), f, Window{}, initial); err == nil {
		t.Fatal("adopted different version during connection")
	}
}

func metadata(c *http.Client, s *Session) (*http.Response, error) {
	mac := hmac.New(sha256.New, s.host.receiver[:])
	mac.Write(s.host.Session[:])
	return c.Post(s.base()+"metadata", "application/octet-stream", bytes.NewReader(mac.Sum(nil)))
}

func TestFailedStartupDoesNotReportPlayback(t *testing.T) {
	f, _ := video(t)
	s, c := fixture(t, context.Background(), f)
	response, e := metadata(c, s)
	if e != nil {
		t.Fatal("metadata")
	}
	data, readErr := io.ReadAll(response.Body)
	if readErr != nil {
		t.Fatal(readErr)
	}
	if err := response.Body.Close(); err != nil {
		t.Error(err)
	}
	if len(data) != 346 {
		t.Fatal("response size")
	}
	endpoint := s.base() + hex.EncodeToString(data[74:106]) + "/stop"
	result, e := c.Post(endpoint, "application/octet-stream", nil)
	if e != nil {
		t.Fatal("failed preflight")
	}
	if err := result.Body.Close(); err != nil {
		t.Error(err)
	}
	select {
	case <-s.Done():
	case <-time.After(time.Second):
		t.Fatal("stale session")
	}
	select {
	case <-s.Opened():
		t.Fatal("false positive")
	default:
	}
}

func TestOnlyStartedResourceCanEndPlayback(t *testing.T) {
	for _, action := range []string{"stop", "ended"} {
		t.Run(action, func(t *testing.T) {
			file, _ := video(t)
			session, client := fixture(t, context.Background(), file)
			res, err := metadata(client, session)
			if err != nil {
				t.Fatal(err)
			}
			if err = res.Body.Close(); err != nil {
				t.Fatal(err)
			}
			uri := session.base() + hex.EncodeToString(session.source.token[:])
			request := func(method, path string, body io.Reader, status int) {
				t.Helper()
				req, e := http.NewRequest(method, path, body)
				if e != nil {
					t.Fatal(e)
				}
				result, e := client.Do(req)
				if e != nil {
					t.Fatal(e)
				}
				if e = result.Body.Close(); e != nil {
					t.Fatal(e)
				}
				if result.StatusCode != status {
					t.Fatalf("status %d, want %d", result.StatusCode, status)
				}
			}
			request("POST", uri+"/ended", nil, 410)
			request("POST", uri+"/started", nil, 204)
			request("POST", session.base()+"wrong/ended", nil, 404)
			request("GET", uri+"/ended", nil, 400)
			request("POST", uri+"/ended", bytes.NewReader([]byte{1}), 400)
			request("POST", uri+"/"+action, nil, 204)
			select {
			case <-session.Done():
				if session.Ended() != (action == "ended") {
					t.Fatal("incorrect terminal state")
				}
			case <-time.After(2 * time.Second):
				t.Fatal("session still active")
			}
		})
	}
}
