package offer

import (
	"context"
	"crypto"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"io"
	"net/http"
	"net/url"
	"sync/atomic"
	"time"

	"flowtv/mac/internal/remote"
)

type SendLink func(*url.URL) error

func EnrollSender(ctx context.Context, control *remote.Control, key crypto.Signer) error {
	site, e := listen(control.Local, control.Remote.Addr())
	if e != nil {
		return e
	}
	site.Recipient = control.ID
	if e = site.enroll(ctx, key, control.Send); e != nil {
		return e
	}
	control.Receiver = site.receiver
	return nil
}
func (ep *endpoint) enroll(ctx context.Context, key crypto.Signer, send SendLink) (failure error) {
	ep.Kind = Enroll
	first, e := SignLaunch(ep.Launch, key)
	if e != nil {
		return errors.Join(e, ep.listener.Close())
	}
	var started atomic.Bool
	confirmed := make(chan error, 1)
	done := ep.serve(ctx, func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "POST" || r.URL.Path != ep.path()+"enroll" || r.ContentLength != 64 ||
			time.Now().After(ep.Expires) || !started.CompareAndSwap(false, true) {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		err := ep.challenge(r.Body, key, send)
		if err != nil {
			w.WriteHeader(http.StatusForbidden)
		} else {
			w.WriteHeader(http.StatusNoContent)
		}
		if flushErr := http.NewResponseController(w).Flush(); err == nil {
			err = flushErr
		}
		confirmed <- err
	})
	defer func() { failure = errors.Join(failure, ep.close()) }()
	if e = send(first); e != nil {
		return e
	}
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-time.After(time.Until(ep.Expires)):
		return context.DeadlineExceeded
	case err := <-confirmed:
		return err
	case err := <-done:
		return err
	}
}
func (ep *endpoint) challenge(input io.Reader, key crypto.Signer, send SendLink) error {
	reply := ep.Launch
	reply.Kind = Confirm
	rand.Read(reply.Nonce[:])
	var receiver [32]byte
	if _, e := io.ReadFull(input, receiver[:]); e != nil {
		return e
	}
	if receiver == [32]byte{} {
		return errInvalid
	}
	reply.Challenge = sha256.Sum256(receiver[:])
	url, e := SignLaunch(reply, key)
	if e != nil {
		return e
	}
	if e = send(url); e != nil {
		return e
	}
	var ack [32]byte
	if _, e = io.ReadFull(input, ack[:]); e != nil {
		return e
	}
	if time.Now().After(ep.Expires) || ack != sha256.Sum256([]byte(url.String())) {
		return errInvalid
	}
	ep.receiver = receiver
	return nil
}
