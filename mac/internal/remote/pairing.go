package remote

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"math/big"
	"time"
)

type CodePrompt func(context.Context) ([]byte, error)

const pairingSecret = 40
const statusBadSecret = 402

func identity(name string) (tls.Certificate, error) {
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		return tls.Certificate{}, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return tls.Certificate{}, err
	}
	now := time.Now()
	template := x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: name},
		NotBefore: now.Add(-time.Hour), NotAfter: now.AddDate(10, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}}
	der, err := x509.CreateCertificate(rand.Reader, &template, &template, &key.PublicKey, key)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, err
}

func proof(input []byte, client, server *rsa.PublicKey) ([]byte, error) {
	defer clear(input)
	var code [3]byte
	defer clear(code[:])
	if len(input) != 6 {
		return nil, ErrInvalidCode
	}
	if _, err := hex.Decode(code[:], input); err != nil {
		return nil, ErrInvalidCode
	}
	h := sha256.New()
	for _, key := range []*rsa.PublicKey{client, server} {
		h.Write(key.N.Bytes())
		h.Write(big.NewInt(int64(key.E)).Bytes())
	}
	h.Write(code[1:])
	digest := h.Sum(nil)
	if digest[0] != code[0] {
		clear(digest)
		return nil, ErrInvalidCode
	}
	return digest, nil
}

func (s *channel) exchange(id, reply uint64, data ...[]byte) error {
	if err := s.write(number(1, 2), number(2, 200), nested(id, data...)); err != nil {
		return err
	}
	m, err := s.read()
	if err != nil {
		return err
	}
	if id == pairingSecret && m.numbers[1] == 2 && m.numbers[2] == statusBadSecret {
		return ErrInvalidCode
	}
	if _, ok := m.bodies[reply]; !ok || m.numbers[1] != 2 || m.numbers[2] != 200 {
		return ErrNegotiation
	}
	return nil
}

func (s *channel) requestCode(name string) error {
	if e := s.exchange(10, 11, nested(1, []byte("atvremote")), nested(2, []byte(name))); e != nil {
		return e
	}
	encoding := nested(1, number(1, 3), number(2, 6))
	if e := s.exchange(20, 20, encoding, number(3, 1)); e != nil {
		return e
	}
	return s.exchange(30, 31, encoding, number(2, 1))
}

func (c *Controller) Pair(ctx context.Context, tv TV, prompt CodePrompt) (result Peer, failure error) {
	client, e := identity(c.name)
	if e != nil {
		return Peer{}, e
	}
	stream, remote, e := openChannel(ctx, tv.Pairing, client, [32]byte{})
	if e != nil {
		return Peer{}, e
	}
	defer func() { failure = stream.Finish(failure) }()
	serverKey, ok := remote.PublicKey.(*rsa.PublicKey)
	if !ok || serverKey == nil || serverKey.N == nil || serverKey.N.BitLen() < 2048 {
		return Peer{}, ErrNegotiation
	}
	if e = stream.requestCode(c.name); e != nil {
		return Peer{}, e
	}
	code, e := prompt(ctx)
	if e != nil {
		clear(code)
		return Peer{}, e
	}
	key, ok := client.PrivateKey.(*rsa.PrivateKey)
	if !ok || key == nil {
		clear(code)
		return Peer{}, ErrNegotiation
	}
	digest, e := proof(code, &key.PublicKey, serverKey)
	if e != nil {
		return Peer{}, e
	}
	defer clear(digest)
	if e = stream.exchange(pairingSecret, 41, nested(1, digest)); e != nil {
		return Peer{}, e
	}
	if e = ctx.Err(); e != nil {
		return Peer{}, e
	}
	peer := Peer{tv.Name, sha256.Sum256(remote.Raw)}
	private := x509.MarshalPKCS1PrivateKey(key)
	defer clear(private)
	encoded, e := json.Marshal(record{Peer: peer, Certificate: client.Certificate[0], Private: private})
	if e != nil {
		return Peer{}, e
	}
	defer clear(encoded)
	if e = c.vault.Save(encoded); e != nil {
		return Peer{}, e
	}
	return peer, nil
}
