package offer

import (
	"bufio"
	"context"
	"crypto/rand"
	"errors"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"testing"
	"time"
)

func TestJavaReceiverWithRealTLS(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	root := os.Getenv("FLOW_JVM_CLASSES")
	process := exec.CommandContext(ctx, "java", "-Djava.awt.headless=true", "-cp", root, "local.flowtv.player.Receive", t.TempDir())
	input, err := process.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	output, err := process.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	if e := process.Start(); e != nil {
		t.Fatal("unable to start receiver")
	}
	defer func() {
		if process.ProcessState == nil {
			if err := process.Process.Kill(); err != nil && !errors.Is(err, os.ErrProcessDone) {
				t.Error(err)
			}
			if err := process.Wait(); err != nil {
				var exit *exec.ExitError
				if !errors.As(err, &exit) {
					t.Error(err)
				}
			}
		}
	}()
	send := func(u *url.URL) error { _, e := input.Write([]byte(u.String() + "\n")); return e }
	scan := bufio.NewScanner(output)
	expect := func(label string) {
		if !scan.Scan() || scan.Text() != label {
			t.Fatal("missing", label)
		}
	}
	expect("ready")
	ip := netip.MustParseAddr("127.0.0.1")
	host, e := listen(ip, ip)
	if e != nil {
		t.Fatal(e)
	}
	host.Endpoint = netip.AddrPortFrom(netip.MustParseAddr("192.168.10.8"), host.Endpoint.Port())
	rand.Read(host.Recipient[:])
	key := signingKey(t)
	if e = host.enroll(ctx, key, send); e != nil {
		t.Fatal("confirmation failed")
	}
	expect("bound")
	local, e := listen(ip, ip)
	if e != nil {
		t.Fatal(e)
	}
	local.Endpoint = netip.AddrPortFrom(host.Endpoint.Addr(), local.Endpoint.Port())
	local.Recipient = host.Recipient
	local.receiver = host.receiver
	local.Kind = Play
	f, _ := video(t)
	session, e := serveFile(ctx, local, f, Window{Start: 4200000, End: 27840000})
	if e != nil {
		t.Fatal(e)
	}
	defer checkClose(t, session)
	session.link, e = SignLaunch(local.Launch, key)
	if e != nil || session.Publish(send) != nil {
		t.Fatal("publish")
	}
	expect("resolved")
	select {
	case <-session.Opened():
		t.Fatal("early receipt")
	default:
	}
	if _, err := input.Write([]byte("start\n")); err != nil {
		t.Fatal(err)
	}
	expect("started")
	select {
	case <-session.Opened():
	case <-ctx.Done():
		t.Fatal("missing acknowledgment")
	}
	expect("stopped")
	select {
	case <-session.Done():
	case <-ctx.Done():
		t.Fatal("missing close")
	}
	checkClose(t, input)
	if e = process.Wait(); e != nil {
		t.Fatal("receiver failed")
	}
}
