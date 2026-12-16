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
	"errors"
	"io"
	"math/big"
	"net"
	"net/netip"
	"net/url"
	"os"
	"strings"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

func checkClose(t *testing.T, item io.Closer) {
	t.Helper()
	if err := item.Close(); err != nil && !errors.Is(err, net.ErrClosed) {
		if _, ok := item.(*tls.Conn); ok && (errors.Is(err, syscall.EPIPE) || errors.Is(err, syscall.ECONNRESET)) {
			return
		}
		t.Error(err)
	}
}

type disconnectedPeer struct{ net.Conn }

func (c disconnectedPeer) Close() error {
	return errors.Join(syscall.EPIPE, c.Conn.Close())
}

func TestAcknowledgedControlDisconnect(t *testing.T) {
	local, peer := net.Pipe()
	checkClose(t, peer)
	control := &Control{channel: &channel{Conn: disconnectedPeer{local}}}
	if err := control.Finish(nil); err != nil {
		t.Fatal("control disconnect revoked the completed request", err)
	}
	if !errors.Is(control.Close(), syscall.EPIPE) {
		t.Fatal("lost the cleanup error")
	}
	if err := control.Finish(ErrNegotiation); !errors.Is(err, ErrNegotiation) || !errors.Is(err, syscall.EPIPE) {
		t.Fatal("failed negotiation must keep both errors")
	}
}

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
	t.Cleanup(func() { checkClose(t, server) })
	go func() {
		for {
			conn, e := server.Accept()
			if e != nil {
				return
			}
			secure, ok := conn.(*tls.Conn)
			if !ok || secure == nil {
				checkClose(t, conn)
				t.Error("expected TLS")
				return
			}
			go func(c *tls.Conn) {
				defer checkClose(t, c)
				if err := c.SetDeadline(time.Now().Add(4 * time.Second)); err != nil {
					t.Error(err)
					return
				}
				if c.Handshake() == nil {
					run(c)
				}
			}(secure)
		}
	}()
	addr, err := netip.ParseAddrPort(server.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	return addr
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
func respond(c *tls.Conn, data string) bool {
	msg, err := hex.DecodeString(data)
	if err != nil {
		panic(err)
	}
	_, err = c.Write(append(binary.AppendUvarint(nil, uint64(len(msg))), msg...))
	return err == nil
}
func (s *receiver) pair(c *tls.Conn) {
	r := bufio.NewReader(c)
	if !bytes.Contains(packet(r), []byte("atvremote")) {
		return
	}
	if !respond(c, "080210c8015a00") {
		return
	}
	if !bytes.Contains(packet(r), []byte{0xa2, 1, 8, 10, 4, 8, 3, 16, 6, 24, 1}) {
		return
	}
	if !respond(c, "080210c801a201081204080310061802") {
		return
	}
	if !bytes.Contains(packet(r), []byte{0xf2, 1, 8, 10, 4, 8, 3, 16, 6, 16, 1}) {
		return
	}
	if !respond(c, "080210c801fa0100") {
		return
	}
	certs := c.ConnectionState().PeerCertificates
	if len(certs) == 0 || certs[0] == nil {
		return
	}
	client, ok := certs[0].PublicKey.(*rsa.PublicKey)
	server, valid := s.identity.PrivateKey.(*rsa.PrivateKey)
	if !ok || !valid || client == nil || server == nil {
		return
	}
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
		if !respond(c, "080210c801ca02220a20"+hex.EncodeToString(digest)) {
			return
		}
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
	if !respond(c, "0a0308ff07") {
		return
	}
	if !bytes.Contains(packet(r), []byte{8, 161, 4}) {
		return
	}
	if !respond(c, "1200") {
		return
	}
	if !bytes.Equal(packet(r), []byte{18, 3, 8, 161, 4}) {
		return
	}
	if !respond(c, "4202082a") {
		return
	}
	if !bytes.Equal(packet(r), []byte{74, 2, 8, 42}) {
		return
	}
	if !respond(c, "c202020801") {
		return
	}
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
	defer checkClose(t, control)
	if control.ID != peer.ID || control.Remote != after.Control {
		t.Fatal("wrong endpoint")
	}
	link, parseErr := url.Parse("flowtv://play/v1?test")
	if parseErr != nil {
		t.Fatal(parseErr)
	}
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
	if _, e := client.Pair(ctx, info, bad); !errors.Is(e, ErrInvalidCode) || len(store.data) != 0 {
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
	link, parseErr := url.Parse("flowtv://play/v1?test")
	if parseErr != nil {
		t.Fatal(parseErr)
	}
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
	defer checkClose(t, ctl)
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
	for _, run := range []func(*tls.Conn){func(*tls.Conn) {}, func(c *tls.Conn) {
		if _, err := io.Copy(io.Discard, c); err != nil && !errors.Is(err, net.ErrClosed) {
			t.Error(err)
		}
	}} {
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
				if !respond(conn, "0a0308ff07") {
					return
				}
			} else {
				if !respond(conn, "0a03088104") {
					return
				}
			}
			if !bytes.Contains(packet(r), []byte{8, mask, 4}) {
				return
			}
			if !respond(conn, "1200") {
				return
			}
			if !bytes.Equal(packet(r), []byte{18, 3, 8, mask, 4}) {
				return
			}
			if !respond(conn, "4202082a") {
				return
			}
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
		link, parseErr := url.Parse("flowtv://play/v1?d=verified")
		if parseErr != nil {
			t.Fatal(parseErr)
		}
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
	info := TV{Name: "Screen", Pairing: tv.endpoint(t, tv.pair), Control: tv.endpoint(t, func(c *tls.Conn) {
		if !respond(c, "0a020821") {
			t.Error("could not send negotiation reply")
		}
	})}
	ctx, controller, _ := env(t, info)
	peer, err := controller.Pair(ctx, info, tv.prompt)
	if err != nil {
		t.Fatal(err)
	}
	_, err = controller.Connect(ctx, peer)
	if err == nil || errors.Is(err, ErrUnavailable) {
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
	defer checkClose(t, ctl)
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
	defer checkClose(t, ctl)
	if ctl.Remote != target.Control || ctl.ID != peer.ID || foreign.links.Load() != 0 {
		t.Fatal("trusted stale address")
	}
}

func TestChangedCertificateRequiresPairingAfterRediscovery(t *testing.T) {
	original, replacement := newReceiver(t), newReceiver(t)
	before, after := original.tv(t), replacement.tv(t)
	ctx, client, vault := env(t)
	peer, err := client.Pair(ctx, before, original.prompt)
	if err != nil {
		t.Fatal(err)
	}
	saved := bytes.Clone(vault.data)
	scans := 0
	client.Discover = func(context.Context) ([]TV, error) {
		scans++
		if scans == 1 {
			return []TV{after}, nil
		}
		return nil, ErrUnavailable
	}
	if _, err = client.Connect(ctx, peer); !errors.Is(err, ErrUnpaired) || errors.Is(err, ErrUnavailable) {
		t.Fatalf("same name with a different certificate needs a new pairing: %v", err)
	}
	if scans != 2 || !bytes.Equal(saved, vault.data) || replacement.links.Load() != 0 {
		t.Fatal("did not preserve the old pairing during rediscovery")
	}
	after.Name = "Another TV"
	scans = 0
	if _, err = client.Connect(ctx, peer); !errors.Is(err, ErrUnavailable) || errors.Is(err, ErrUnpaired) {
		t.Fatalf("unrelated device prompted for pairing: %v", err)
	}
}

func TestSelectedCertificateChangeSurvivesEmptyScan(t *testing.T) {
	original, replacement := newReceiver(t), newReceiver(t)
	ctx, client, _ := env(t)
	peer, err := client.Pair(ctx, original.tv(t), original.prompt)
	if err != nil {
		t.Fatal(err)
	}
	if _, err = client.ConnectSelected(ctx, peer, replacement.tv(t)); !errors.Is(err, ErrUnpaired) {
		t.Fatalf("lost selected TV identity failure: %v", err)
	}
}

func TestPairingHandshakeFailsBeforeCode(t *testing.T) {
	tv := newReceiver(t)
	target := TV{Pairing: tv.endpoint(t, func(conn *tls.Conn) {
		if packet(bufio.NewReader(conn)) != nil && !respond(conn, "080210c801a20100") {
			t.Error("failed to send unexpected handshake reply")
		}
	})}
	ctx, client, vault := env(t)
	_, err := client.Pair(ctx, target, func(context.Context) ([]byte, error) {
		t.Fatal("code requested after a failed handshake")
		return nil, context.Canceled
	})
	if !errors.Is(err, ErrNegotiation) || errors.Is(err, ErrUnpaired) || len(vault.data) != 0 {
		t.Fatalf("handshake failure mistaken for a code error: %v", err)
	}
}

func TestTVRejectsSubmittedCode(t *testing.T) {
	client, server := net.Pipe()
	defer checkClose(t, client)
	stream := &channel{Conn: client, reader: bufio.NewReader(client)}
	done := make(chan error, 1)
	go func() {
		defer checkClose(t, server)
		if packet(bufio.NewReader(server)) == nil {
			done <- io.ErrUnexpectedEOF
			return
		}
		_, err := server.Write([]byte{5, 8, 2, 16, 146, 3})
		done <- err
	}()
	err := stream.exchange(40, 41, nested(1, make([]byte, 32)))
	if replyErr := <-done; replyErr != nil || !errors.Is(err, ErrInvalidCode) {
		t.Fatal("incorrect response to a rejected code", err, replyErr)
	}
}

func TestPairingConnectionRefusedBeforeCode(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	address := netip.MustParseAddrPort(listener.Addr().String())
	checkClose(t, listener)
	ctx, client, _ := env(t)
	_, err = client.Pair(ctx, TV{Pairing: address}, func(context.Context) ([]byte, error) {
		t.Fatal("prompted before connecting")
		return nil, context.Canceled
	})
	if !errors.Is(err, syscall.ECONNREFUSED) || !errors.Is(err, ErrConnection) || errors.Is(err, ErrUnpaired) {
		t.Fatalf("lost connection error: %v", err)
	}
}

func TestNoDiscoveryWhenCanceled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	client := New(new(memoryVault), func(context.Context) ([]TV, error) { t.Fatal("discovery after cancellation"); return nil, nil }, "test")
	if _, err := client.Connect(ctx, Peer{}); !errors.Is(err, context.Canceled) {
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
	defer checkClose(t, control)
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
	if _, err = c.Find(ctx); !errors.Is(err, context.Canceled) || scans != 2 {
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
	defer checkClose(t, connection)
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
	defer checkClose(t, connection)
	if connection.Remote != target.Control || wrong.links.Load() != 0 {
		t.Fatal("stale address trusted")
	}
}
