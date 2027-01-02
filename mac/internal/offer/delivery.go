package offer

import (
	"context"
	"crypto"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"flowtv/mac/internal/remote"
)

type Session struct {
	host     *endpoint
	source   *original
	link     *url.URL
	resource string
	once     sync.Once
	closeErr error
	ended    bool
	lease    atomic.Int64
	closed   chan struct{}
	start    *playbackStart
	metadata sync.Mutex
	sent     atomic.Int64
}

func Start(ctx context.Context, file *os.File, control *remote.Control, key crypto.Signer, initial os.FileInfo) (*Session, error) {
	host, e := listen(control.Local, control.Remote.Addr())
	if e != nil {
		return nil, errors.Join(e, file.Close())
	}
	host.Kind, host.Recipient = Play, control.ID
	host.receiver = control.Receiver
	if host.receiver == [32]byte{} {
		return nil, errors.Join(errInvalid, host.listener.Close(), file.Close())
	}
	session, e := serveSelected(ctx, host, file, Window{}, initial)
	if e != nil {
		return nil, e
	}
	offer := host.Launch
	session.link, e = SignLaunch(offer, key)
	if e != nil {
		return nil, errors.Join(e, session.Close())
	}
	return session, nil
}

func serveFile(ctx context.Context, ep *endpoint, file *os.File, window Window) (*Session, error) {
	info, e := file.Stat()
	if e != nil {
		return nil, errors.Join(e, ep.listener.Close(), file.Close())
	}
	return serveSelected(ctx, ep, file, window, info)
}
func serveSelected(ctx context.Context, ep *endpoint, file *os.File, window Window, initial os.FileInfo) (*Session, error) {
	original, e := inspectSelected(ctx, file, window, initial)
	if e != nil || ctx.Err() != nil {
		if e == nil {
			e = ctx.Err()
		}
		return nil, errors.Join(e, ep.listener.Close(), file.Close())
	}
	ep.Expires = time.Now().Add(startupBudget)
	s := &Session{host: ep, source: original, start: newPlaybackStart(ep.Expires), closed: make(chan struct{}), resource: ep.path() + hex.EncodeToString(original.token[:])}
	s.renew()
	done := ep.serve(ctx, s.handle)
	go s.manage(ctx, done)
	return s, nil
}

func (s *Session) Publish(send SendLink) error {
	if !s.source.unchanged() || s.start.metadataBudget() == 0 {
		return errSource
	}
	select {
	case <-s.closed:
		return errSource
	default:
		return send(s.Link())
	}
}
func (s *Session) Link() *url.URL {
	copy := *s.link
	return &copy
}
func (s *Session) base() string                         { return "https://" + s.host.listener.Addr().String() + s.host.path() }
func (s *Session) Opened() <-chan struct{}              { return s.start.opened }
func (s *Session) Done() <-chan struct{}                { return s.closed }
func (s *Session) Startup() (bool, int64)               { return s.start.connected(), s.sent.Load() }
func (s *Session) OpeningStatus() (bool, time.Duration) { return s.start.status() }
func (s *Session) Close() error {
	s.shutdown(nil)
	return s.closeErr
}
func (s *Session) Ended() bool {
	select {
	case <-s.closed:
		return s.ended
	default:
		return false
	}
}
func (s *Session) shutdown(cause error) {
	s.finish(cause, false)
}
func (s *Session) finish(cause error, ended bool) {
	s.once.Do(func() {
		s.start.stop(false)
		s.closeErr = errors.Join(cause, s.host.close(), s.source.file.Close())
		s.ended = ended && s.closeErr == nil
		close(s.closed)
	})
}

const playbackGrace = 15 * time.Minute

func (s *Session) renew() {
	limit := 90 * time.Second
	select {
	case <-s.Opened():
		limit = playbackGrace
	default:
	}
	next := time.Now().Add(limit).UnixNano()
	for previous := s.lease.Load(); next > previous; previous = s.lease.Load() {
		if s.lease.CompareAndSwap(previous, next) {
			return
		}
	}
}
func (s *Session) manage(ctx context.Context, done <-chan error) {
	check := time.NewTicker(5 * time.Second)
	defer check.Stop()
	defer s.shutdown(nil)
	for {
		select {
		case <-s.closed:
			return
		case <-ctx.Done():
			return
		case err := <-done:
			if !errors.Is(err, http.ErrServerClosed) {
				s.shutdown(err)
			}
			return
		case now := <-check.C:
			if now.UnixNano() > s.lease.Load() {
				return
			}
		}
	}
}
func (s *Session) authorized(r *http.Request) bool {
	if r.Method != "POST" || r.ContentLength != 32 || s.host.receiver == [32]byte{} {
		return false
	}
	var proof [32]byte
	if _, e := io.ReadFull(r.Body, proof[:]); e != nil {
		return false
	}
	mac := hmac.New(sha256.New, s.host.receiver[:])
	mac.Write(s.host.Session[:])
	return hmac.Equal(mac.Sum(nil), proof[:])
}

func (s *Session) handle(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "private, no-store")
	if !s.source.unchanged() {
		w.WriteHeader(http.StatusPreconditionFailed)
		return
	}
	switch r.URL.Path {
	case s.host.path() + "metadata":
		if !s.authorized(r) {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if !s.metadata.TryLock() {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		defer s.metadata.Unlock()
		budget := s.start.metadataBudget()
		if budget == 0 {
			w.WriteHeader(http.StatusGone)
			return
		}
		meta := append([]byte{1}, s.host.Session[:]...)
		meta = append(meta, s.source.metadata...)
		w.Header().Set("Flow-Title", base64.RawURLEncoding.EncodeToString([]byte(filepath.Base(s.source.file.Name()))))
		w.Header().Set("Flow-Startup-Ms", strconv.FormatInt(budget, 10))
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Length", strconv.Itoa(len(meta)))
		if n, err := w.Write(meta); err != nil || n != len(meta) {
			return
		}
		s.start.metadataSent()
	case s.resource:
		s.rangeRead(w, r)
	case s.resource + "/started", s.resource + "/heartbeat", s.resource + "/stop", s.resource + "/ended":
		if r.Method != "POST" || r.ContentLength != 0 {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		ended := r.URL.Path == s.resource+"/ended"
		if ended || r.URL.Path == s.resource+"/stop" {
			if !s.start.stop(ended) {
				w.WriteHeader(http.StatusGone)
				return
			}
			w.WriteHeader(http.StatusNoContent)
			if err := http.NewResponseController(w).Flush(); err != nil {
				s.shutdown(err)
				return
			}
			go s.finish(nil, ended)
			return
		}
		if r.URL.Path == s.resource+"/started" && !s.start.acknowledge() {
			w.WriteHeader(http.StatusGone)
			return
		}
		opened, left := s.start.status()
		if !opened && left <= 0 {
			w.WriteHeader(http.StatusGone)
			return
		}
		s.renew()
		if opened {
			w.Header().Set("Flow-Playback", "started")
		} else {
			w.Header().Set("Flow-Playback", "pending")
		}
		w.WriteHeader(http.StatusNoContent)
	default:
		w.WriteHeader(http.StatusNotFound)
	}
}

type startupWriter struct {
	http.ResponseWriter
	sent    *atomic.Int64
	partial bool
}

func (w *startupWriter) WriteHeader(status int) {
	w.partial = status == http.StatusPartialContent
	w.ResponseWriter.WriteHeader(status)
}

func (w *startupWriter) Write(data []byte) (int, error) {
	n, err := w.ResponseWriter.Write(data)
	if w.partial {
		w.sent.Add(int64(n))
	}
	return n, err
}

func (s *Session) rangeRead(w http.ResponseWriter, r *http.Request) {
	o := s.source
	if r.Method != "GET" || r.Header.Get("If-Match") != o.etag() {
		w.WriteHeader(http.StatusPreconditionFailed)
		return
	}
	ranges := r.Header.Values("Range")
	if len(ranges) != 1 || !strings.HasPrefix(ranges[0], "bytes=") || strings.Contains(ranges[0], ",") || r.Header.Get("If-Range") != "" {
		w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
		return
	}
	s.renew()
	w.Header().Set("ETag", o.etag())
	w.Header().Set("Content-Type", o.mime)
	select {
	case <-s.Opened():
	default:
		w = &startupWriter{ResponseWriter: w, sent: &s.sent}
	}
	content := io.NewSectionReader(o, 0, o.identity.length)
	http.ServeContent(w, r, "", time.Time{}, content)
}
