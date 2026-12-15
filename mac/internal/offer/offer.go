package offer

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"net/netip"
	"net/url"
	"time"
)

type Action byte

const (
	Play Action = iota + 1
	Enroll
	Confirm
)

const linkPrefix = "flowtv://play/v1?d="

var errInvalid = errors.New("link_invalid")

type Launch struct {
	Kind        Action
	Endpoint    netip.AddrPort
	Expires     time.Time
	Nonce       [16]byte
	Session     [16]byte
	Certificate [32]byte
	Recipient   [32]byte
	Challenge   [32]byte
}

func (l Launch) valid() bool {
	ip := l.Endpoint.Addr()
	return ip.Is4() && ip.IsPrivate() && l.Endpoint.Port() >= 1024 &&
		l.Kind >= Play && l.Kind <= Confirm && l.Expires.UnixMilli() > 0 &&
		l.Nonce != [16]byte{} && l.Session != [16]byte{} && l.Certificate != [32]byte{} && l.Recipient != [32]byte{} &&
		(l.Kind == Confirm) == (l.Challenge != [32]byte{})
}
func (l Launch) encode(public []byte) []byte {
	data := []byte{byte(l.Kind)}
	data = append(data, l.Endpoint.Addr().AsSlice()...)
	data = binary.BigEndian.AppendUint16(data, l.Endpoint.Port())
	data = binary.BigEndian.AppendUint64(data, uint64(l.Expires.UnixMilli()))
	data = append(data, l.Nonce[:]...)
	data = append(data, l.Session[:]...)
	data = append(data, l.Certificate[:]...)
	data = append(data, l.Recipient[:]...)
	data = append(data, l.Challenge[:]...)
	return append(data, public...)
}

func SignLaunch(l Launch, signer crypto.Signer) (*url.URL, error) {
	if !l.valid() || signer == nil {
		return nil, errInvalid
	}
	pub, ok := signer.Public().(*ecdsa.PublicKey)
	if !ok || pub.Curve != elliptic.P256() {
		return nil, errInvalid
	}
	key, e := x509.MarshalPKIXPublicKey(pub)
	if e != nil {
		return nil, e
	}
	body := linkPrefix + base64.RawURLEncoding.EncodeToString(l.encode(key))
	digest := sha256.Sum256([]byte(body))
	signature, e := signer.Sign(rand.Reader, digest[:], crypto.SHA256)
	if e != nil {
		return nil, e
	}
	return url.Parse(body + "." + base64.RawURLEncoding.EncodeToString(signature))
}
