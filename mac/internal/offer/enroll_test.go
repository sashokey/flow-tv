package offer

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"fmt"
	"net/netip"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestEnrollment(t *testing.T) {
	for _, outcome := range []string{"lost", "unsaved", "valid", "forged"} {
		valid := outcome == "valid"
		ctx, stop := context.WithTimeout(context.Background(), 3*time.Second)
		ip := netip.MustParseAddr("127.0.0.1")
		site, e := listen(ip, ip)
		if e != nil {
			t.Fatal(e)
		}
		site.Endpoint = netip.MustParseAddrPort("192.168.10.8:34567")
		site.Recipient = sample(t).Recipient
		sent := make(chan *url.URL, 2)
		result := make(chan error, 1)
		key := signingKey(t)
		go func() { result <- site.enroll(ctx, key, func(u *url.URL) error { sent <- u; return nil }) }()
		select {
		case <-sent:
		case <-ctx.Done():
			t.Fatal("missing first link")
		}
		roots := x509.NewCertPool()
		roots.AddCert(site.cert.Leaf)
		addr := site.listener.Addr().String()
		conn, dialErr := tls.Dial("tcp", addr, &tls.Config{RootCAs: roots})
		if dialErr != nil {
			t.Fatal(dialErr)
		}
		if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
			t.Fatal(err)
		}
		if sha256.Sum256(conn.ConnectionState().PeerCertificates[0].Raw) != site.Certificate {
			t.Fatal("certificate not bound")
		}
		var challenge [32]byte
		rand.Read(challenge[:])
		if _, err := fmt.Fprintf(conn, "POST %senroll HTTP/1.1\r\nHost: %s\r\nContent-Length: 64\r\nConnection: close\r\n\r\n", site.path(), addr); err != nil {
			t.Fatal(err)
		}
		if _, err := conn.Write(challenge[:]); err != nil {
			t.Fatal(err)
		}
		var expected [32]byte
		select {
		case proof := <-sent:
			expected = sha256.Sum256([]byte(proof.String()))
			data, decodeErr := base64.RawURLEncoding.DecodeString(strings.Split(proof.Query().Get("d"), ".")[0])
			commitment := sha256.Sum256(challenge[:])
			if decodeErr != nil || len(data) != 234 || data[0] != 3 || !bytes.Equal(data[111:143], commitment[:]) {
				t.Fatal("wrong proof")
			}
		case <-ctx.Done():
			t.Fatal("no proof")
		}
		switch outcome {
		case "valid":
			if _, err := conn.Write(expected[:]); err != nil {
				t.Fatal(err)
			}
		case "lost":
			stale := sha256.Sum256(challenge[:])
			if _, err := conn.Write(stale[:]); err != nil {
				t.Fatal(err)
			}
		case "unsaved":
			checkClose(t, conn)
		case "forged":
			expected[0] ^= 1
			if _, err := conn.Write(expected[:]); err != nil {
				t.Fatal(err)
			}
		}
		status := ""
		if outcome != "unsaved" {
			var err error
			status, err = bufio.NewReader(conn).ReadString('\n')
			checkClose(t, conn)
			if err != nil {
				t.Fatal(err)
			}
		}
		if strings.Contains(status, " 204 ") != valid {
			t.Fatal("bad reply")
		}
		if valid {
			if <-result != nil {
				t.Fatal("missing confirmation")
			}
		} else {
			stop()
			if <-result == nil {
				t.Fatal("accepted incorrect ack")
			}
		}
		stop()
	}
}
func TestServerCertificateForJava(t *testing.T) {
	ip := netip.MustParseAddr("192.168.10.8")
	pair, e := newCertificate(ip)
	if e != nil {
		t.Fatal(e)
	}
	if pair.Leaf.Issuer.String() == "" || pair.Leaf.Subject.String() == "" {
		t.Fatal("empty certificate issuer or subject")
	}
	if pair.Leaf.VerifyHostname(ip.String()) != nil || pair.Leaf.VerifyHostname("192.168.10.9") == nil {
		t.Fatal("wrong IP binding")
	}
}
