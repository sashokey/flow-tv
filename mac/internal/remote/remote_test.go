package remote

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/binary"
	"encoding/hex"
	"io"
	"math/big"
	"net"
	"net/netip"
	"net/url"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type memoryVault struct{ data []byte }

func (v *memoryVault) Save(b []byte) error   { v.data = bytes.Clone(b); return nil }
func (v *memoryVault) Load() ([]byte, error) { return bytes.Clone(v.data), nil }

type receiver struct {
	identity tls.Certificate
	code     chan []byte
	links    atomic.Int32
	events   atomic.Int32
	received chan string
}

func newReceiver(t *testing.T) *receiver {
	t.Helper()
	k, e := rsa.GenerateKey(rand.Reader, 2048)
	if e != nil {
		t.Fatal(e)
	}
	tmpl := x509.Certificate{SerialNumber: big.NewInt(2), NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, e := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &k.PublicKey, k)
	if e != nil {
		t.Fatal(e)
	}
	return &receiver{identity: tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}, code: make(chan []byte, 2), received: make(chan string, 2)}
}
func (s *receiver) endpoint(t *testing.T, run func(*tls.Conn)) netip.AddrPort {
	t.Helper()
	server, e := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{s.identity}, ClientAuth: tls.RequireAnyClientCert})
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { server.Close() })
	go func() {
		for {
			conn, e := server.Accept()
			if e != nil {
				return
			}
			go func(c *tls.Conn) {
				defer c.Close()
				c.SetDeadline(time.Now().Add(4 * time.Second))
				if c.Handshake() == nil {
					run(c)
				}
			}(conn.(*tls.Conn))
		}
	}()
	return server.Addr().(*net.TCPAddr).AddrPort()
}

func packet(r *bufio.Reader) []byte {
	size, e := binary.ReadUvarint(r)
	if e != nil || size > 4096 {
		return nil
	}
	payload := make([]byte, size)
	if _, e = io.ReadFull(r, payload); e != nil {
		return nil
	}
	return payload
}
func respond(c *tls.Conn, data string) {
	msg, _ := hex.DecodeString(data)
	c.Write(append(binary.AppendUvarint(nil, uint64(len(msg))), msg...))
}
func (s *receiver) pair(c *tls.Conn) {
	r := bufio.NewReader(c)
	if !bytes.Contains(packet(r), []byte("atvremote")) {
		return
	}
	respond(c, "080210c8015a00")
	if !bytes.Contains(packet(r), []byte{0xa2, 1, 8, 10, 4, 8, 3, 16, 6, 24, 1}) {
		return
	}
	respond(c, "080210c801a201081204080310061802")
	if !bytes.Contains(packet(r), []byte{0xf2, 1, 8, 10, 4, 8, 3, 16, 6, 16, 1}) {
		return
	}
	respond(c, "080210c801fa0100")
	client := c.ConnectionState().PeerCertificates[0].PublicKey.(*rsa.PublicKey)
	server := s.identity.PrivateKey.(*rsa.PrivateKey)
	h := sha256.New()
	for _, key := range []*rsa.PublicKey{client, &server.PublicKey} {
		h.Write(key.N.Bytes())
		h.Write([]byte{1, 0, 1})
	}
	entropy := make([]byte, 2)
	rand.Read(entropy)
	h.Write(entropy)
	digest := h.Sum(nil)
	s.code <- []byte(hex.EncodeToString(append([]byte{digest[0]}, entropy...)))
	if bytes.Equal(packet(r), append([]byte{8, 2, 16, 200, 1, 194, 2, 34, 10, 32}, digest...)) {
		respond(c, "080210c801ca02220a20"+hex.EncodeToString(digest))
	}
}
func parseAppLink(data []byte) (string, bool) {
	reader := bytes.NewReader(data)
	for _, expected := range []uint64{90<<3 | 2, 1<<3 | 2} {
		tag, err := binary.ReadUvarint(reader)
		if err != nil || tag != expected {
			return "", false
		}
		length, err := binary.ReadUvarint(reader)
		if err != nil || length != uint64(reader.Len()) || length == 0 {
			return "", false
		}
	}
	return string(data[len(data)-reader.Len():]), true
}
func (s *receiver) control(c *tls.Conn) {
	r := bufio.NewReader(c)
	respond(c, "0a0308ff07")
	if !bytes.Contains(packet(r), []byte{8, 161, 4}) {
		return
	}
	respond(c, "1200")
	if !bytes.Equal(packet(r), []byte{18, 3, 8, 161, 4}) {
		return
	}
	respond(c, "4202082a")
	if !bytes.Equal(packet(r), []byte{74, 2, 8, 42}) {
		return
	}
	respond(c, "c202020801")
	for {
		p := packet(r)
		if len(p) < 5 {
			return
		}
		if p[0] == 82 {
			s.events.Add(1)
			return
		}
		raw, ok := parseAppLink(p)
		if !ok {
			return
		}
		s.links.Add(1)
		s.received <- raw
	}
}
func (s *receiver) tv(t *testing.T) TV {
	return TV{Name: "Screen", Control: s.endpoint(t, s.control), Pairing: s.endpoint(t, s.pair)}
}
func (s *receiver) prompt(ctx context.Context) ([]byte, error) {
	select {
	case b := <-s.code:
		return b, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}
func env(t *testing.T, entries ...TV) (context.Context, *Controller, *memoryVault) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	t.Cleanup(cancel)
	vault := new(memoryVault)
	return ctx, New(vault, func(context.Context) ([]TV, error) { return entries, nil }, "local.flowtv.sender"), vault
}
func TestRemoteIdentity(t *testing.T) {
	good, wrong := newReceiver(t), newReceiver(t)
	before := good.tv(t)
	other, after := wrong.tv(t), good.tv(t)
	ctx, client, _ := env(t, other, after)
	peer, e := client.Pair(ctx, before, good.prompt)
	if e != nil {
		t.Fatal(e)
	}
	control, e := client.Connect(ctx, peer)
	if e != nil {
		t.Fatal(e)
	}
	defer control.Close()
	if control.ID != peer.ID || control.Remote != after.Control {
		t.Fatal("wrong endpoint")
	}
	link, _ := url.Parse("flowtv://play/v1?test")
	if e = control.Send(link); e != nil {
		t.Fatal(e)
	}
	select {
	case <-good.received:
	case <-ctx.Done():
		t.Fatal("no launch")
	}
	if wrong.links.Load() != 0 {
		t.Fatal("contacted another player")
	}
}
func TestPairAndReconnect(t *testing.T) {
	tv := newReceiver(t)
	info := tv.tv(t)
	ctx, client, store := env(t, info)
	bad := func(ctx context.Context) ([]byte, error) {
		code, e := tv.prompt(ctx)
		if e == nil {
			if code[0] == 'a' {
				code[0] = 'b'
			} else {
				code[0] = 'a'
			}
		}
		return code, e
	}
	if _, e := client.Pair(ctx, info, bad); e == nil || len(store.data) != 0 {
		t.Fatal("saved rejected pairing")
	}
	peer, e := client.Pair(ctx, info, tv.prompt)
	if e != nil {
		t.Fatal(e)
	}
	next, e := client.Paired()
	if e != nil || next.ID != peer.ID || next.ID != sha256.Sum256(tv.identity.Certificate[0]) {
		t.Fatal("identity not persisted")
	}
}
func TestLaunchCommand(t *testing.T) {
	tv := newReceiver(t)
	info := tv.tv(t)
	ctx, client, _ := env(t, info)
	peer, e := client.Pair(ctx, info, tv.prompt)
	if e != nil {
		t.Fatal(e)
	}
	link, _ := url.Parse("flowtv://play/v1?test")
	if e = client.Launch(ctx, peer, link); e != nil {
		t.Fatal(e)
	}
	select {
	case got := <-tv.received:
		if got != link.String() {
			t.Fatal("bad link")
		}
	case <-ctx.Done():
		t.Fatal("not received")
	}
	if tv.links.Load() != 1 || tv.events.Load() != 0 {
		t.Fatal("unexpected command")
	}
}
func TestLaunchLengths(t *testing.T) {
	tv := newReceiver(t)
	info := tv.tv(t)
	ctx, client, _ := env(t, info)
	peer, e := client.Pair(ctx, info, tv.prompt)
	if e != nil {
		t.Fatal(e)
	}
	ctl, e := client.Connect(ctx, peer)
	if e != nil {
		t.Fatal(e)
	}
	defer ctl.Close()
	transfer := func(raw string) string {
		link, e := url.Parse(raw)
		if e != nil || ctl.Send(link) != nil {
			t.Fatal("send failed")
		}
		select {
		case got := <-tv.received:
			if got != raw {
				t.Fatal("bytes changed")
			}
			return got
		case <-time.After(time.Second):
			t.Fatalf("no launch at %d bytes", len(raw))
		}
		return ""
	}
	prefix := "flowtv://play/v1?d="
	for _, n := range []int{125, 126, 127, 128, 426} {
		transfer(prefix + strings.Repeat("a", n-len(prefix)))
	}
	if path := os.Getenv("FLOW_TRANSPORT"); path != "" {
		data, e := os.ReadFile(path)
		if e != nil {
			t.Fatal(e)
		}
		lines := strings.Split(string(data), "\n")
		for i, line := range lines {
			name, value, ok := strings.Cut(line, "=")
			if ok && strings.HasPrefix(value, prefix) {
				lines[i] = name + "=" + transfer(value)
			}
		}
		if e = os.WriteFile(path+".received", []byte(strings.Join(lines, "\n")), 0600); e != nil {
			t.Fatal(e)
		}
	}
}

func TestTimeoutAndDisconnect(t *testing.T) {
	tv := newReceiver(t)
	for _, run := range []func(*tls.Conn){func(*tls.Conn) {}, func(c *tls.Conn) { io.Copy(io.Discard, c) }} {
		ctx, client, store := env(t)
		ctx, cancel := context.WithTimeout(ctx, 300*time.Millisecond)
		_, e := client.Pair(ctx, TV{Pairing: tv.endpoint(t, run)}, tv.prompt)
		cancel()
		if e == nil || len(store.data) != 0 {
			t.Fatal("accepted failed pairing")
		}
	}
}
func TestTruncatedOrDuplicatePacket(t *testing.T) {
	for _, p := range [][]byte{{8}, {8, 1, 8, 2}, {10, 255, 255, 255, 255, 127}, {0, 0}} {
		if _, e := decode(p); e == nil {
			t.Fatal("ambiguous response")
		}
	}
}
func TestInvalidLaunchFrame(t *testing.T) {
	for _, data := range [][]byte{{210, 5, 3, 10, 1, 'x', 9}, {210, 5, 4, 10, 1, 'x', 9}, {210, 5, 3, 10, 2, 'x'}, {210, 5, 128}, {210, 5, 3, 10, 128, 1}} {
		if _, ok := parseAppLink(data); ok {
			t.Fatal("accepted malformed frame")
		}
	}
}
func TestActiveWithoutPowerEvent(t *testing.T) {
	for _, powerSupported := range []bool{false, true} {
		tv := newReceiver(t)
		delivered := make(chan bool, 1)
		info := TV{Name: "Screen", Pairing: tv.endpoint(t, tv.pair)}
		info.Control = tv.endpoint(t, func(conn *tls.Conn) {
			r := bufio.NewReader(conn)
			mask := byte(129)
			if powerSupported {
				mask = 161
				respond(conn, "0a0308ff07")
			} else {
				respond(conn, "0a03088104")
			}
			if !bytes.Contains(packet(r), []byte{8, mask, 4}) {
				return
			}
			respond(conn, "1200")
			if !bytes.Equal(packet(r), []byte{18, 3, 8, mask, 4}) {
				return
			}
			respond(conn, "4202082a")
			if !bytes.Equal(packet(r), []byte{74, 2, 8, 42}) {
				return
			}
			raw, ok := parseAppLink(packet(r))
			delivered <- ok && raw == "flowtv://play/v1?d=verified"
		})
		ctx, controller, _ := env(t, info)
		peer, err := controller.Pair(ctx, info, tv.prompt)
		if err != nil {
			t.Fatal(err)
		}
		bounded, cancel := context.WithTimeout(ctx, 1500*time.Millisecond)
		link, _ := url.Parse("flowtv://play/v1?d=verified")
		err = controller.Launch(bounded, peer, link)
		cancel()
		if err != nil {
			t.Fatalf("power supported %v: active remote not used: %v", powerSupported, err)
		}
		select {
		case ok := <-delivered:
			if !ok {
				t.Fatal("incorrect launch")
			}
		case <-ctx.Done():
			t.Fatal("missing launch")
		}
	}
}

func TestConnectedButUnsupported(t *testing.T) {
	tv := newReceiver(t)
	info := TV{Name: "Screen", Pairing: tv.endpoint(t, tv.pair), Control: tv.endpoint(t, func(c *tls.Conn) { respond(c, "0a020821") })}
	ctx, controller, _ := env(t, info)
	peer, err := controller.Pair(ctx, info, tv.prompt)
	if err != nil {
		t.Fatal(err)
	}
	_, err = controller.Connect(ctx, peer)
	if err == nil || err == ErrUnavailable {
		t.Fatal("incorrect discovery error for reachable device")
	}
}
func TestFreshDiscoveryOnMissedAdvertisement(t *testing.T) {
	tv := newReceiver(t)
	info := tv.tv(t)
	ctx, client, _ := env(t, info)
	peer, err := client.Pair(ctx, info, tv.prompt)
	if err != nil {
		t.Fatal(err)
	}
	scans := 0
	client.Discover = func(context.Context) ([]TV, error) {
		scans++
		if scans == 1 {
			return nil, ErrUnavailable
		}
		return []TV{info}, nil
	}
	ctl, err := client.Connect(ctx, peer)
	if err != nil {
		t.Fatal("failed to rediscover paired identity after missed advertisement")
	}
	defer ctl.Close()
	if ctl.Remote != info.Control || ctl.ID != peer.ID || scans != 2 {
		t.Fatal("incorrect discovery retry")
	}
}

func TestRedetectAfterAddressChange(t *testing.T) {
	correct := newReceiver(t)
	foreign := newReceiver(t)
	target := correct.tv(t)
	stale := foreign.tv(t)
	ctx, client, _ := env(t, target)
	peer, err := client.Pair(ctx, target, correct.prompt)
	if err != nil {
		t.Fatal(err)
	}
	scans := 0
	client.Discover = func(context.Context) ([]TV, error) {
		scans++
		if scans == 1 {
			return []TV{stale}, nil
		}
		return []TV{target}, nil
	}
	ctl, err := client.Connect(ctx, peer)
	if err != nil {
		t.Fatal("old address prevented identity recovery")
	}
	defer ctl.Close()
	if ctl.Remote != target.Control || ctl.ID != peer.ID || foreign.links.Load() != 0 {
		t.Fatal("trusted stale address")
	}
}

func TestNoDiscoveryWhenCanceled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	client := New(new(memoryVault), func(context.Context) ([]TV, error) { t.Fatal("discovery after cancellation"); return nil, nil }, "test")
	if _, err := client.Connect(ctx, Peer{}); err != context.Canceled {
		t.Fatal("expected canceled")
	}
}
func TestBindingSurvivesReconnect(t *testing.T) {
	tv := newReceiver(t)
	info := tv.tv(t)
	ctx, client, _ := env(t, info)
	peer, e := client.Pair(ctx, info, tv.prompt)
	if e != nil {
		t.Fatal(e)
	}
	var proof [32]byte
	rand.Read(proof[:])
	if client.BindReceiver(Peer{}, proof) == nil {
		t.Fatal("unrelated device")
	}
	if e = client.BindReceiver(peer, proof); e != nil {
		t.Fatal(e)
	}
	control, e := client.Connect(ctx, peer)
	if e != nil {
		t.Fatal(e)
	}
	defer control.Close()
	if control.Receiver != proof {
		t.Fatal("receiver binding missing after reconnect")
	}
}
func TestSetupRetriesLateAnnouncement(t *testing.T) {
	target := TV{Name: "Screen", Control: netip.MustParseAddrPort("192.168.10.14:6466")}
	scans := 0
	c := New(&memoryVault{}, func(context.Context) ([]TV, error) {
		scans++
		if scans == 1 {
			return nil, ErrUnavailable
		}
		return []TV{target}, nil
	}, "test")
	found, err := c.Find(context.Background())
	if err != nil || len(found) != 1 || found[0] != target || scans != 2 {
		t.Fatal("late service lost")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err = c.Find(ctx); err != context.Canceled || scans != 2 {
		t.Fatal("stale discovery")
	}
}
func TestSelectedTVNeedsNoSecondAdvertisement(t *testing.T) {
	tv := newReceiver(t)
	selected := tv.tv(t)
	ctx, c, _ := env(t)
	peer, err := c.Pair(ctx, selected, tv.prompt)
	if err != nil {
		t.Fatal(err)
	}
	c.Discover = func(context.Context) ([]TV, error) { t.Fatal("repeated initial discovery"); return nil, ErrUnavailable }
	connection, err := c.ConnectSelected(ctx, peer, selected)
	if err != nil {
		t.Fatal(err)
	}
	defer connection.Close()
	if connection.ID != peer.ID || connection.Remote != selected.Control {
		t.Fatal("unverified selection")
	}
}
func TestSelectedAddressReassigned(t *testing.T) {
	tv, wrong := newReceiver(t), newReceiver(t)
	target, other := tv.tv(t), wrong.tv(t)
	ctx, c, _ := env(t, target)
	peer, err := c.Pair(ctx, target, tv.prompt)
	if err != nil {
		t.Fatal(err)
	}
	connection, err := c.ConnectSelected(ctx, peer, other)
	if err != nil {
		t.Fatal(err)
	}
	defer connection.Close()
	if connection.Remote != target.Control || wrong.links.Load() != 0 {
		t.Fatal("stale address trusted")
	}
}
