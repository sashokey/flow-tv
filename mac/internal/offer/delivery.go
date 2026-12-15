package offer

import (
	"context"
	"crypto"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"net/url"
	"os"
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
	lease    atomic.Int64
	closed   chan struct{}
	opened   chan struct{}
	observed sync.Once
}

func Start(ctx context.Context, file *os.File, control *remote.Control, key crypto.Signer, initial os.FileInfo) (*Session, error) {
	host, e := listen(control.Local, control.Remote.Addr())
	if e != nil {
		file.Close()
		return nil, e
	}
	host.Kind, host.Recipient = Play, control.ID
	host.receiver = control.Receiver
	if host.receiver == [32]byte{} {
		host.listener.Close()
		file.Close()
		return nil, errInvalid
	}
	session, e := serveSelected(ctx, host, file, Window{}, initial)
	if e != nil {
		return nil, e
	}
	offer := host.Launch
	offer.Expires = time.Now().Add(45 * time.Second)
	session.link, e = SignLaunch(offer, key)
	if e != nil {
		session.Close()
		return nil, e
	}
	return session, nil
}

func serveFile(ctx context.Context, ep *endpoint, file *os.File, window Window) (*Session, error) {
	info, e := file.Stat()
	if e != nil {
		ep.listener.Close()
		file.Close()
		return nil, e
	}
	return serveSelected(ctx, ep, file, window, info)
}
func serveSelected(ctx context.Context, ep *endpoint, file *os.File, window Window, initial os.FileInfo) (*Session, error) {
	original, e := inspectSelected(ctx, file, window, initial)
	if e != nil || ctx.Err() != nil {
		ep.listener.Close()
		file.Close()
		if e == nil {
			e = ctx.Err()
		}
		return nil, e
	}
	s := &Session{host: ep, source: original, opened: make(chan struct{}), closed: make(chan struct{}), resource: ep.path() + hex.EncodeToString(original.token[:])}
	s.renew()
	done := ep.serve(ctx, s.handle)
	go s.manage(ctx, done)
	return s, nil
}

func (s *Session) Publish(send SendLink) error {
	if !s.source.unchanged() {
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
func (s *Session) base() string            { return "https://" + s.host.listener.Addr().String() + s.host.path() }
func (s *Session) Opened() <-chan struct{} { return s.opened }
func (s *Session) Done() <-chan struct{}   { return s.closed }
func (s *Session) Close() error {
	var e error
	s.once.Do(func() {
		s.host.close()
		e = s.source.file.Close()
		close(s.closed)
	})
	return e
}
func (s *Session) renew() { s.lease.Store(time.Now().Add(90 * time.Second).UnixNano()) }
func (s *Session) manage(ctx context.Context, done <-chan error) {
	check := time.NewTicker(5 * time.Second)
	defer check.Stop()
	defer s.Close()
	for {
		select {
		case <-s.closed:
			return
		case <-ctx.Done():
			return
		case <-done:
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
		meta := append([]byte{1}, s.host.Session[:]...)
		meta = append(meta, s.source.metadata...)
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Length", strconv.Itoa(len(meta)))
		w.Write(meta)
	case s.resource + "/started":
		if r.Method != "POST" || r.ContentLength != 0 {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		s.renew()
		w.WriteHeader(http.StatusNoContent)
		s.observed.Do(func() { close(s.opened) })
	case s.resource:
		s.rangeRead(w, r)
	case s.resource + "/heartbeat", s.resource + "/stop":
		if r.Method != "POST" || r.ContentLength != 0 {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		s.renew()
		w.WriteHeader(http.StatusNoContent)
		if strings.HasSuffix(r.URL.Path, "/stop") {
			http.NewResponseController(w).Flush()
			go s.Close()
		}
	default:
		w.WriteHeader(http.StatusNotFound)
	}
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
	content := io.NewSectionReader(o, 0, o.identity.length)
	http.ServeContent(w, r, "", time.Time{}, content)
}
