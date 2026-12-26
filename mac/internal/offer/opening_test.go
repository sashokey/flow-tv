package offer

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"testing/synctest"
	"time"
)

func launchSession() *Session {
	return &Session{start: newPlaybackStart(time.Now().Add(45 * time.Second))}
}

func TestFirstMetadataStartsOnePlaybackBudget(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		session := launchSession()
		if opened, left := session.OpeningStatus(); opened || left != 45*time.Second {
			t.Fatal("unclaimed launch")
		}
		time.Sleep(2 * time.Second)
		session.start.metadataSent()
		if opened, left := session.OpeningStatus(); opened || left != 45*time.Second {
			t.Fatal("delivery used playback time")
		}
		time.Sleep(2 * time.Second)
		session.start.metadataSent()
		if opened, left := session.OpeningStatus(); opened || left != 43*time.Second || session.start.metadataBudget() != 43000 {
			t.Fatal("late sender return extended playback time")
		}
		time.Sleep(43 * time.Second)
		session.start.metadataSent()
		if opened, left := session.OpeningStatus(); opened || left != 0 || session.start.acknowledge() {
			t.Fatal("repeated metadata granted a new budget")
		}
	})
}

func TestExpiredLinkCannotStartNewPlaybackBudget(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		session := launchSession()
		time.Sleep(45 * time.Second)
		session.start.metadataSent()
		if opened, left := session.OpeningStatus(); opened || left > 0 || session.start.acknowledge() {
			t.Fatal("late metadata revived expired admission")
		}
	})
}

func TestOpeningAtDeadline(t *testing.T) {
	for _, before := range []bool{false, true} {
		synctest.Test(t, func(t *testing.T) {
			session := launchSession()
			session.start.metadataSent()
			timer := time.NewTimer(45 * time.Second)
			defer timer.Stop()
			time.Sleep(45*time.Second - time.Nanosecond)
			if before && !session.start.acknowledge() {
				t.Fatal("timely start rejected")
			}
			<-timer.C
			opened, left := session.OpeningStatus()
			if opened != before || left != 0 || session.start.acknowledge() != before {
				t.Fatal("deadline changed the outcome")
			}
		})
	}
}

func TestPlaybackReceiptState(t *testing.T) {
	f, _ := video(t)
	session, client := fixture(t, context.Background(), f)
	res, err := metadata(client, session)
	if err != nil {
		t.Fatal(err)
	}
	data, err := io.ReadAll(res.Body)
	if closeErr := res.Body.Close(); closeErr != nil {
		t.Error(closeErr)
	}
	if err != nil || len(data) != 346 {
		t.Fatal("metadata")
	}
	uri := session.base() + hex.EncodeToString(data[74:106])
	for _, step := range []struct{ path, state string }{
		{"/heartbeat", "pending"},
		{"/started", "started"},
		{"/heartbeat", "started"},
		{"/started", "started"},
	} {
		response, e := client.Post(uri+step.path, "application/octet-stream", nil)
		if e != nil {
			t.Fatal(e)
		}
		if closeErr := response.Body.Close(); closeErr != nil {
			t.Error(closeErr)
		}
		state := response.Header.Values("Flow-Playback")
		if response.StatusCode != 204 || len(state) != 1 || state[0] != step.state {
			t.Errorf("%s did not report %s", step.path, step.state)
		}
		select {
		case <-session.Opened():
			if step.state != "started" {
				t.Fatal("heartbeat opened playback")
			}
		default:
			if step.state != "pending" {
				t.Fatal("started was not recorded")
			}
		}
	}
}

func TestOpeningUsesSignedPrecision(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		s := launchSession()
		s.start.expires = s.start.expires.Add(900 * time.Microsecond)
		time.Sleep(45 * time.Second)
		if time.Now().UnixMilli() != s.start.expires.UnixMilli() {
			t.Fatal("clock")
		}
		s.start.metadataSent()
		if seen, _ := s.Startup(); seen || s.start.acknowledge() {
			t.Fatal("admitted expired millisecond")
		}
	})
}

func TestOpeningClockAdjustments(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start := time.Now()
		expires := start.Add(45 * time.Second)
		ahead := newPlaybackStart(expires)
		behind := newPlaybackStart(expires)
		playing := newPlaybackStart(expires)
		time.Sleep(5 * time.Second)
		playing.metadataSent()
		now := time.Now()
		forward := now.Add(2 * time.Minute).UnixMilli()
		if ahead.admission(now, forward) || ahead.metadataBudget() != 0 {
			t.Fatal("signed deadline ignored or revived")
		}
		if playing.admission(now, forward) {
			t.Fatal("new admission after clock correction")
		}
		time.Sleep(40 * time.Second)
		if behind.admission(time.Now(), start.Add(-2*time.Minute).UnixMilli()) {
			t.Fatal("monotonic admission limit extended")
		}
		if opened, left := playing.status(); opened || left != 5*time.Second || !playing.acknowledge() {
			t.Fatal("clock adjustment closed admitted playback")
		}
	})
}

type pausedStop struct {
	*httptest.ResponseRecorder
	entered chan struct{}
	resume  chan struct{}
}

func (p *pausedStop) Flush() {
	close(p.entered)
	<-p.resume
	p.ResponseRecorder.Flush()
}

func TestOpeningCannotOutliveRelease(t *testing.T) {
	for _, step := range []string{"close", "stop", "flushing"} {
		t.Run(step, func(t *testing.T) {
			f, _ := video(t)
			s, c := fixture(t, context.Background(), f)
			response, err := metadata(c, s)
			if err != nil {
				t.Fatal(err)
			}
			_, err = io.Copy(io.Discard, response.Body)
			if closeErr := response.Body.Close(); closeErr != nil {
				t.Error(closeErr)
			}
			if err != nil || response.StatusCode != 200 {
				t.Fatal("metadata")
			}
			entered := make(chan struct{})
			proceed := make(chan struct{})
			result := make(chan bool, 1)
			go func() {
				same := s.source.unchanged()
				close(entered)
				<-proceed
				result <- same && s.start.acknowledge()
			}()
			<-entered
			var flush *pausedStop
			switch step {
			case "close":
				checkClose(t, s)
			case "stop":
				r, e := c.Post(s.base()+s.resource[len(s.host.path()):]+"/stop", "application/octet-stream", nil)
				if e != nil {
					t.Fatal(e)
				}
				if closeErr := r.Body.Close(); closeErr != nil {
					t.Error(closeErr)
				}
				if r.StatusCode != 204 {
					t.Fatal("stop")
				}
			case "flushing":
				flush = &pausedStop{httptest.NewRecorder(), make(chan struct{}), make(chan struct{})}
				req := httptest.NewRequest(http.MethodPost, s.resource+"/stop", nil)
				go s.handle(flush, req)
				select {
				case <-flush.entered:
				case <-time.After(2 * time.Second):
					t.Fatal("no stop")
				}
			}
			if flush == nil {
				select {
				case <-s.Done():
				case <-time.After(2 * time.Second):
					t.Fatal("no close")
				}
			}
			close(proceed)
			accepted := <-result
			if flush != nil {
				close(flush.resume)
			}
			select {
			case <-s.Done():
			case <-time.After(2 * time.Second):
				t.Fatal("late stop")
			}
			if accepted {
				t.Error("accepted a late start after cancellation")
			}
			select {
			case <-s.Opened():
				t.Error("closed session was opened")
			default:
			}
		})
	}
}

func TestMetadataReportsRemainingStartupTime(t *testing.T) {
	file, _ := video(t)
	session, client := fixture(t, context.Background(), file)
	budget := func() int64 {
		t.Helper()
		response, err := metadata(client, session)
		if err != nil {
			t.Fatal(err)
		}
		_, err = io.Copy(io.Discard, response.Body)
		if closeErr := response.Body.Close(); closeErr != nil {
			t.Error(closeErr)
		}
		if err != nil || response.StatusCode != http.StatusOK {
			t.Fatal("metadata")
		}
		values := response.Header.Values("Flow-Startup-Ms")
		if len(values) != 1 {
			t.Fatal("missing startup duration")
		}
		n, e := strconv.ParseInt(values[0], 10, 64)
		if e != nil || n <= 0 || n > 45000 {
			t.Fatal("invalid duration")
		}
		return n
	}
	first := budget()
	time.Sleep(20 * time.Millisecond)
	second := budget()
	if first != 45000 || second >= first {
		t.Fatal("replayed deadline")
	}
}

type heldMetadata struct {
	*httptest.ResponseRecorder
	entered chan struct{}
	release chan struct{}
	result  string
}

func (w *heldMetadata) Write(data []byte) (int, error) {
	close(w.entered)
	<-w.release
	switch w.result {
	case "error":
		return 0, io.ErrClosedPipe
	case "short":
		return len(data) - 1, nil
	default:
		return w.ResponseRecorder.Write(data)
	}
}

func TestMetadataOverlap(t *testing.T) {
	for _, step := range []string{"sent", "error", "short"} {
		t.Run(step, func(t *testing.T) {
			f, _ := video(t)
			s, _ := fixture(t, context.Background(), f)
			send := func(w http.ResponseWriter) {
				mac := hmac.New(sha256.New, s.host.receiver[:])
				mac.Write(s.host.Session[:])
				s.handle(w, httptest.NewRequest(http.MethodPost, s.host.path()+"metadata", bytes.NewReader(mac.Sum(nil))))
			}
			first := &heldMetadata{httptest.NewRecorder(), make(chan struct{}), make(chan struct{}), step}
			done := make(chan struct{})
			go func() { defer close(done); send(first) }()
			select {
			case <-first.entered:
			case <-time.After(2 * time.Second):
				t.Fatal("metadata write missing")
			}
			other := httptest.NewRecorder()
			send(other)
			premature, _ := s.Startup()
			close(first.release)
			<-done
			if other.Code != http.StatusServiceUnavailable || other.Header().Get("Flow-Startup-Ms") != "" || premature {
				t.Error("overlapping response granted a second budget")
			}
			if seen, _ := s.Startup(); seen != (step == "sent") {
				t.Error("failed write started playback budget")
			}
			time.Sleep(10 * time.Millisecond)
			again := httptest.NewRecorder()
			send(again)
			ms, err := strconv.Atoi(again.Header().Get("Flow-Startup-Ms"))
			if again.Code != http.StatusOK || err != nil || ms <= 0 || ms > 45000 || (ms == 45000) != (step != "sent") {
				t.Fatal("incorrect retry budget")
			}
		})
	}
}
