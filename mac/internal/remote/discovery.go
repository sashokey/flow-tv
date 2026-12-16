package remote

import (
	"bufio"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"net"
	"net/netip"
	"time"
)

type TV struct {
	Name    string
	Control netip.AddrPort
	Pairing netip.AddrPort
}
type Peer struct {
	Name string
	ID   [32]byte
}
type Vault interface {
	Save([]byte) error
	Load() ([]byte, error)
}

type record struct {
	Receiver    [32]byte
	Peer        Peer
	Certificate []byte
	Private     []byte
}
type Controller struct {
	vault    Vault
	Discover func(context.Context) ([]TV, error)
	name     string
}

func New(v Vault, browse func(context.Context) ([]TV, error), name string) *Controller {
	return &Controller{v, browse, name}
}

var ErrNegotiation = errors.New("remote_failed")
var ErrUnavailable = errors.New("no_tv")
var ErrUnpaired = errors.New("pair_required")
var ErrInvalidCode = errors.New("pair_failed")
var ErrConnection = errors.New("connection_failed")

const discoveryAttempts = 2

func (c *Controller) load() (record, error) {
	encoded, e := c.vault.Load()
	if e != nil {
		return record{}, e
	}
	defer clear(encoded)
	var r record
	if json.Unmarshal(encoded, &r) != nil || r.Peer.ID == [32]byte{} || len(r.Certificate) == 0 || len(r.Private) == 0 {
		return record{}, ErrUnpaired
	}
	return r, nil
}
func (c *Controller) BindReceiver(peer Peer, receiver [32]byte) error {
	r, e := c.load()
	if e != nil {
		return e
	}
	defer clear(r.Private)
	if peer.ID != r.Peer.ID || receiver == [32]byte{} {
		return ErrUnpaired
	}
	r.Receiver = receiver
	data, e := json.Marshal(r)
	if e != nil {
		return e
	}
	defer clear(data)
	return c.vault.Save(data)
}
func (c *Controller) Paired() (Peer, error) {
	r, e := c.load()
	clear(r.Private)
	return r.Peer, e
}
func openChannel(ctx context.Context, target netip.AddrPort, client tls.Certificate, expected [32]byte) (*channel, *x509.Certificate, error) {
	if !target.IsValid() || target.Port() == 0 {
		return nil, nil, ErrUnavailable
	}
	config := &tls.Config{MinVersion: tls.VersionTLS12, InsecureSkipVerify: true,
		GetClientCertificate: func(*tls.CertificateRequestInfo) (*tls.Certificate, error) { return &client, nil },
		VerifyConnection: func(state tls.ConnectionState) error {
			if len(state.PeerCertificates) == 0 || state.PeerCertificates[0] == nil {
				return ErrNegotiation
			}
			if expected != [32]byte{} && sha256.Sum256(state.PeerCertificates[0].Raw) != expected {
				return ErrUnpaired
			}
			return nil
		}}
	dialer := tls.Dialer{Config: config, NetDialer: &net.Dialer{Timeout: 4 * time.Second}}
	conn, e := dialer.DialContext(ctx, "tcp4", target.String())
	if e != nil {
		if ctx.Err() != nil {
			return nil, nil, ctx.Err()
		}
		if errors.Is(e, ErrUnpaired) || errors.Is(e, ErrNegotiation) {
			return nil, nil, e
		}
		return nil, nil, errors.Join(ErrConnection, e)
	}
	secure, ok := conn.(*tls.Conn)
	if !ok || secure == nil {
		return nil, nil, errors.Join(ErrUnavailable, conn.Close())
	}
	certificates := secure.ConnectionState().PeerCertificates
	if len(certificates) == 0 || certificates[0] == nil {
		return nil, nil, errors.Join(ErrNegotiation, conn.Close())
	}
	ch := &channel{Conn: secure, reader: bufio.NewReader(secure)}
	context.AfterFunc(ctx, ch.shutdown)
	return ch, certificates[0], nil
}

func (c *Controller) Find(ctx context.Context) ([]TV, error) {
	for attempt := 0; attempt < discoveryAttempts; attempt++ {
		if e := ctx.Err(); e != nil {
			return nil, e
		}
		entries, e := c.Discover(ctx)
		if e == nil && len(entries) > 0 {
			return entries, nil
		}
		if e != nil && !errors.Is(e, ErrUnavailable) {
			return nil, e
		}
	}
	return nil, ErrUnavailable
}

func (c *Controller) Connect(ctx context.Context, peer Peer) (*Control, error) {
	return c.ConnectSelected(ctx, peer, TV{})
}

func (c *Controller) ConnectSelected(ctx context.Context, peer Peer, selected TV) (*Control, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	saved, e := c.load()
	if e != nil || saved.Peer.ID != peer.ID {
		return nil, ErrUnpaired
	}
	defer clear(saved.Private)
	key, e := x509.ParsePKCS1PrivateKey(saved.Private)
	if e != nil {
		return nil, ErrUnpaired
	}
	cert := tls.Certificate{Certificate: [][]byte{saved.Certificate}, PrivateKey: key}
	var active *Control
	problem := ErrUnavailable
	if selected.Control.IsValid() {
		active, problem = connectPaired(ctx, []TV{selected}, peer, cert)
	}
	for attempt := 0; attempt < discoveryAttempts && retryDiscovery(problem); attempt++ {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		entries, err := c.Discover(ctx)
		if err != nil {
			if errors.Is(err, ErrUnavailable) {
				continue
			}
			return nil, err
		}
		active, err = connectPaired(ctx, entries, peer, cert)
		problem = connectionResult(problem, err)
	}
	if problem != nil {
		return nil, problem
	}
	active.Receiver = saved.Receiver
	return active, nil
}

func retryDiscovery(err error) bool {
	return errors.Is(err, ErrUnavailable) || errors.Is(err, ErrConnection) || errors.Is(err, ErrUnpaired)
}

func connectionResult(previous, current error) error {
	if !retryDiscovery(current) || errors.Is(previous, ErrUnavailable) {
		return current
	}
	if errors.Is(previous, ErrConnection) && errors.Is(current, ErrUnpaired) {
		return current
	}
	return previous
}

func connectPaired(ctx context.Context, entries []TV, peer Peer, cert tls.Certificate) (*Control, error) {
	problem := ErrUnavailable
	for _, tv := range entries {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		stream, _, err := openChannel(ctx, tv.Control, cert, peer.ID)
		if err != nil {
			if tv.Name == peer.Name {
				problem = connectionResult(problem, err)
			}
			continue
		}
		problem = ErrNegotiation
		addr, ok := stream.LocalAddr().(*net.TCPAddr)
		if !ok || addr == nil {
			problem = errors.Join(problem, stream.Close())
			continue
		}
		ctl := &Control{channel: stream, ID: peer.ID, Remote: tv.Control, Local: addr.AddrPort().Addr().Unmap()}
		if err = ctl.negotiate(); err == nil {
			go ctl.keepAlive()
			return ctl, nil
		}
		problem = errors.Join(problem, stream.Close())
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	return nil, problem
}
