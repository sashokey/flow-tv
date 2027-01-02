package offer

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"strconv"
	"sync/atomic"
	"testing"
	"time"
)

func TestJavaReceiverWithRealTLS(t *testing.T) {
	for _, loss := range []string{"none", "request", "response", "late", "closed", "pending", "reordered", "invalid", "budget"} {
		t.Run(loss, func(t *testing.T) { receiveMovie(t, loss) })
	}
}

func receiveMovie(t *testing.T, loss string) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	root := os.Getenv("FLOW_JVM_CLASSES")
	process := exec.CommandContext(ctx, "java", "-Djava.awt.headless=true", "-cp", root, "local.flowtv.player.Receive", t.TempDir(), loss)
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
	window := Window{Start: 4200000, End: 27840000}
	var session *Session
	traffic := startTraffic{submitted: make(chan struct{}), reply: make(chan struct{})}
	if loss == "none" {
		session, e = serveFile(ctx, local, f, window)
	} else {
		session, e = interruptStart(ctx, local, f, window, loss, &traffic)
	}
	if e != nil {
		t.Fatal(e)
	}
	defer checkClose(t, session)
	session.link, e = SignLaunch(local.Launch, key)
	if e != nil || session.Publish(send) != nil {
		t.Fatal("publish")
	}
	release := func(command, event string) {
		t.Helper()
		select {
		case <-traffic.submitted:
		case <-ctx.Done():
			t.Fatal("no request to delay")
		}
		if _, err := input.Write([]byte(command + "\n")); err != nil {
			t.Fatal(err)
		}
		expect(event)
		close(traffic.reply)
	}
	if loss == "budget" {
		release("advance", "advanced")
		if !scan.Scan() {
			t.Fatal("no client duration")
		}
		left, err := strconv.ParseInt(scan.Text(), 10, 64)
		granted := traffic.granted.Load()
		if err != nil || left <= 0 || granted > 15000 || left != granted-4000 {
			t.Fatalf("client remaining %d, granted %d, delayed 4000", left, granted)
		}
		t.Logf("second metadata grant %d ms, delay 4000 ms, remaining %d ms", granted, left)
	}
	expect("resolved")
	select {
	case <-session.Opened():
		t.Fatal("early receipt")
	default:
	}
	command := "start\n"
	if loss != "none" && loss != "request" && loss != "response" {
		command = loss + "\n"
	}
	if _, err := input.Write([]byte(command)); err != nil {
		t.Fatal(err)
	}
	switch loss {
	case "budget":
		expect("started")
		if traffic.metadata.Load() != 2 || traffic.attempts.Load() != 1 {
			t.Fatal("expected a single replay of metadata")
		}
	case "invalid":
		release("expire", "expired")
		expect("denied")
		if traffic.attempts.Load() != 1 {
			t.Fatal("retried malformed response")
		}
	case "late":
		expect("available")
		if traffic.attempts.Load() != 2 || traffic.recovered.Load() != 1 {
			t.Fatal("missing final attempt or successful heartbeat after restoration")
		}
	case "closed":
		expect("failed")
		if traffic.attempts.Load() != 1 || traffic.recovered.Load() != 0 {
			t.Fatal("unexpected response after closure")
		}
	case "pending":
		expect("failed")
		if traffic.attempts.Load() != 1 || traffic.waiting.Load() < 2 || traffic.recovered.Load() != 0 {
			t.Fatal("pending heartbeat incorrectly resolved playback")
		}
	case "reordered":
		expect("available")
		if traffic.attempts.Load() != 1 || traffic.waiting.Load() == 0 || traffic.recovered.Load() != 1 {
			t.Fatal("missing confirmation after pending heartbeat")
		}
	default:
		expect("started")
		if loss != "none" && traffic.attempts.Load() != 2 {
			t.Fatal("expected one repeated start signal")
		}
	}
	rejected := loss == "closed" || loss == "pending" || loss == "invalid"
	select {
	case <-session.Opened():
		if rejected {
			t.Fatal("closed session was opened")
		}
	default:
		if !rejected {
			t.Fatal("missing acknowledgment")
		}
	}
	expect("stopped")
	select {
	case <-session.Done():
	case <-ctx.Done():
		t.Fatal("missing close")
	}
	if session.Ended() != (loss == "none") {
		t.Fatal("incorrect playback completion")
	}
	checkClose(t, input)
	if e = process.Wait(); e != nil {
		t.Fatal("receiver failed")
	}
}

type startTraffic struct {
	metadata  atomic.Int32
	granted   atomic.Int64
	submitted chan struct{}
	reply     chan struct{}
	attempts  atomic.Int32
	waiting   atomic.Int32
	recovered atomic.Int32
}

type heartbeatResult struct {
	http.ResponseWriter
	traffic *startTraffic
}

func (w heartbeatResult) WriteHeader(status int) {
	w.ResponseWriter.WriteHeader(status)
	if status == http.StatusNoContent {
		switch w.Header().Get("Flow-Playback") {
		case "pending":
			w.traffic.waiting.Add(1)
		case "started":
			w.traffic.recovered.Add(1)
		}
	}
}

func interruptStart(ctx context.Context, local *endpoint, f *os.File, window Window, loss string, traffic *startTraffic) (*Session, error) {
	source, err := inspect(ctx, f, window)
	if err != nil {
		return nil, errors.Join(err, f.Close(), local.listener.Close())
	}
	s := &Session{host: local, source: source, start: newPlaybackStart(local.Expires), closed: make(chan struct{}),
		resource: local.path() + hex.EncodeToString(source.token[:])}
	s.renew()
	origin := time.Now()
	var restore atomic.Int64
	reordered := make(chan struct{})
	var notified atomic.Bool
	done := local.serve(ctx, func(w http.ResponseWriter, r *http.Request) {
		if loss == "budget" && r.URL.Path == s.host.path()+"metadata" {
			n := traffic.metadata.Add(1)
			if n == 2 {
				close(traffic.submitted)
				select {
				case <-traffic.reply:
				case <-ctx.Done():
					return
				}
			}
			s.handle(w, r)
			if n == 1 {
				s.start.mu.Lock()
				s.start.startBy = s.start.startBy.Add(-30 * time.Second)
				s.start.mu.Unlock()
				panic(http.ErrAbortHandler)
			}
			if granted, err := strconv.ParseInt(w.Header().Get("Flow-Startup-Ms"), 10, 64); err == nil {
				traffic.granted.Store(granted)
			}
			return
		}
		if r.URL.Path == s.resource+"/started" {
			n := traffic.attempts.Add(1)
			if loss == "budget" {
				s.handle(w, r)
				return
			}
			if loss == "invalid" {
				if n == 1 {
					close(traffic.submitted)
				}
				select {
				case <-traffic.reply:
					w.Header().Set("Flow-Playback", "unknown")
					w.WriteHeader(http.StatusNoContent)
				case <-ctx.Done():
				}
				return
			}
			if loss == "reordered" {
				restore.Store(1)
				select {
				case <-reordered:
					time.Sleep(200 * time.Millisecond)
					s.handle(w, r)
				case <-ctx.Done():
				}
				return
			}
			if loss == "pending" {
				restore.Store(1)
				panic(http.ErrAbortHandler)
			}
			if loss == "closed" {
				s.shutdown(nil)
				return
			}
			if loss == "late" {
				if n == 1 {
					s.handle(w, r)
					restore.Store(int64(time.Since(origin) + 5*time.Second))
				}
				panic(http.ErrAbortHandler)
			}
			if n == 1 && loss == "response" {
				s.handle(w, r)
			}
			if n == 1 {
				panic(http.ErrAbortHandler)
			}
		}
		if until := restore.Load(); until != 0 && r.URL.Path == s.resource+"/heartbeat" {
			if int64(time.Since(origin)) < until {
				panic(http.ErrAbortHandler)
			}
			s.handle(heartbeatResult{w, traffic}, r)
			if loss == "reordered" && notified.CompareAndSwap(false, true) {
				close(reordered)
			}
			return
		}
		s.handle(w, r)
	})
	go s.manage(ctx, done)
	return s, nil
}
