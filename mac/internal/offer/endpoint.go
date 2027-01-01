package offer

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"errors"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/netip"
	"time"
)

type endpoint struct {
	receiver [32]byte
	Launch
	listener net.Listener
	server   *http.Server
	cert     tls.Certificate
	remote   netip.Addr
}

func newCertificate(address netip.Addr) (tls.Certificate, error) {
	private, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		return tls.Certificate{}, e
	}
	serial, e := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if e != nil {
		return tls.Certificate{}, e
	}
	now := time.Now()
	template := x509.Certificate{Subject: pkix.Name{CommonName: "local.flowtv.sender"}, SerialNumber: serial, NotBefore: now.Add(-time.Hour), NotAfter: now.AddDate(0, 0, 7),
		IPAddresses: []net.IP{address.AsSlice()}, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, e := x509.CreateCertificate(rand.Reader, &template, &template, &private.PublicKey, private)
	if e != nil {
		return tls.Certificate{}, e
	}
	leaf, e := x509.ParseCertificate(der)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: private, Leaf: leaf}, e
}
func listen(local, remote netip.Addr) (*endpoint, error) {
	cert, e := newCertificate(local)
	if e != nil {
		return nil, e
	}
	listener, e := net.ListenTCP("tcp4", &net.TCPAddr{IP: local.AsSlice()})
	if e != nil {
		return nil, e
	}
	ep := &endpoint{listener: listener, cert: cert, remote: remote}
	address, ok := listener.Addr().(*net.TCPAddr)
	if !ok || address == nil {
		return nil, errors.Join(errInvalid, listener.Close())
	}
	ep.Endpoint = address.AddrPort()
	ep.Certificate = sha256.Sum256(cert.Leaf.Raw)
	ep.Expires = time.Now().Add(45 * time.Second)
	rand.Read(ep.Nonce[:])
	rand.Read(ep.Session[:])
	return ep, nil
}
func (ep *endpoint) path() string {
	return "/s/" + base64.RawURLEncoding.EncodeToString(ep.Session[:]) + "/"
}

func (ep *endpoint) serve(ctx context.Context, handle http.HandlerFunc) <-chan error {
	done := make(chan error, 1)
	ep.server = &http.Server{ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 50 * time.Second, IdleTimeout: 30 * time.Second,
		MaxHeaderBytes: 8192, ErrorLog: log.New(io.Discard, "", 0),
		BaseContext: func(net.Listener) context.Context { return ctx },
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			peer, e := netip.ParseAddrPort(r.RemoteAddr)
			if e != nil || peer.Addr().Unmap() != ep.remote || r.Host != ep.listener.Addr().String() || r.RequestURI != r.URL.Path {
				w.WriteHeader(http.StatusForbidden)
				return
			}
			handle(w, r)
		})}
	if ep.Kind == Play {
		ep.server.IdleTimeout = playbackGrace
	}
	socket := tls.NewListener(ep.listener, &tls.Config{Certificates: []tls.Certificate{ep.cert}, MinVersion: tls.VersionTLS12})
	go func() { done <- ep.server.Serve(socket) }()
	return done
}
func (ep *endpoint) close() error {
	serverErr := ep.server.Close()
	listenerErr := ep.listener.Close()
	if errors.Is(listenerErr, net.ErrClosed) {
		return serverErr
	}
	return errors.Join(serverErr, listenerErr)
}
