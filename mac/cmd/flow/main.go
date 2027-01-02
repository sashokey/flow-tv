package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"errors"
	"net/url"
	"os"
	"runtime"
	"strings"
	"sync"
	"time"

	"flowtv/mac/internal/offer"
	"flowtv/mac/internal/platform"
	"flowtv/mac/internal/remote"
)

func loadSigningKey(vault remote.Vault) (*ecdsa.PrivateKey, error) {
	b, e := vault.Load()
	if e == nil {
		defer clear(b)
		key, err := x509.ParseECPrivateKey(b)
		if err != nil || key.Curve != elliptic.P256() {
			return nil, remote.ErrUnpaired
		}
		return key, nil
	}
	if !errors.Is(e, platform.ErrNotFound) {
		return nil, e
	}
	key, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		return nil, e
	}
	encoded, e := x509.MarshalECPrivateKey(key)
	if e != nil {
		return nil, e
	}
	defer clear(encoded)
	if e = vault.Save(encoded); e != nil {
		return nil, e
	}
	return key, nil
}

var errLaunch = errors.New("player_unreachable")

func stagingVault() *pendingVault {
	return newPendingVault(platform.FileStore{Account: "remote"}, platform.FileStore{Account: "pending-remote"})
}
func setup(ctx context.Context, c *remote.Controller) (result remote.Peer, failure error) {
	trial := stagingVault()
	defer trial.close()
	staging := remote.New(trial, platform.Discover, platform.Text("app_name"))
	var selected remote.TV
	peer, e := staging.Paired()
	if errors.Is(e, platform.ErrNotFound) {
		items, err := c.Find(ctx)
		if err != nil {
			return remote.Peer{}, err
		}
		platform.Progress(ctx, "", 0)
		selected, err = platform.Select(items)
		if err != nil {
			return remote.Peer{}, err
		}
		platform.Progress(ctx, "connecting_tv", 0)
		peer, e = staging.Pair(ctx, selected, platform.Prompt)
	}
	if e != nil {
		return remote.Peer{}, e
	}
	key, e := loadSigningKey(platform.FileStore{Account: "signing"})
	if e != nil {
		return remote.Peer{}, e
	}
	control, e := staging.ConnectSelected(ctx, peer, selected)
	if e != nil {
		return remote.Peer{}, e
	}
	defer func() { failure = control.Finish(failure) }()
	if e = offer.EnrollSender(ctx, control, key); e != nil {
		return remote.Peer{}, errLaunch
	}
	if e = staging.BindReceiver(peer, control.Receiver); e != nil {
		return remote.Peer{}, e
	}
	return peer, trial.commit()
}

type pairingFlow struct {
	notice func(platform.Key, string, platform.Key) bool
	reset  func() error
	setup  func(context.Context) (remote.Peer, error)
}

func recoveryOptions(err error) (platform.Key, platform.Key) {
	switch {
	case errors.Is(err, remote.ErrInvalidCode):
		return "pair_failed", "repair"
	case errors.Is(err, remote.ErrUnpaired):
		return "pair_required", "repair"
	case errors.Is(err, remote.ErrUnavailable):
		return "no_tv", "retry"
	case errors.Is(err, remote.ErrNegotiation):
		return "remote_failed", "retry"
	case errors.Is(err, errLaunch):
		return "player_unreachable", "repair"
	case errors.Is(err, errInvalidFile):
		return "source_invalid", ""
	default:
		return "connection_failed", "retry"
	}
}

func (flow pairingFlow) choice(ctx context.Context, err error) platform.Key {
	if ctx.Err() != nil || errors.Is(err, context.Canceled) {
		return ""
	}
	message, action := recoveryOptions(err)
	platform.Progress(ctx, "", 0)
	if !flow.notice(message, "", action) || ctx.Err() != nil {
		return ""
	}
	return action
}

func (flow pairingFlow) configure(ctx context.Context, action platform.Key) (remote.Peer, error) {
	for action != "" && ctx.Err() == nil {
		if action == "repair" {
			if err := flow.reset(); err != nil {
				return remote.Peer{}, err
			}
		}
		attempt, cancel := context.WithTimeout(ctx, 3*time.Minute)
		peer, err := flow.setup(attempt)
		cancel()
		if err == nil {
			return peer, nil
		}
		action = flow.choice(ctx, err)
	}
	return remote.Peer{}, context.Canceled
}

func (flow pairingFlow) recover(ctx context.Context, err error) error {
	action := flow.choice(ctx, err)
	if action == "retry" {
		return nil
	}
	_, err = flow.configure(ctx, action)
	return err
}

func verifiedPeer(c *remote.Controller) (remote.Peer, error) {
	peer, err := c.Paired()
	if err != nil {
		return remote.Peer{}, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	control, err := c.Connect(ctx, peer)
	if err != nil {
		return remote.Peer{}, err
	}
	return peer, control.Finish(nil)
}

func (flow pairingFlow) showSetup(c *remote.Controller) {
	peer, err := verifiedPeer(c)
	for {
		action := platform.Key("repair")
		switch {
		case errors.Is(err, platform.ErrNotFound):
			action = "retry"
		case err == nil:
			if !flow.notice("ready", peer.Name, action) {
				return
			}
		case errors.Is(err, remote.ErrUnavailable):
			if !flow.notice("no_tv", "", action) {
				return
			}
		default:
			action = flow.choice(context.Background(), err)
			if action == "retry" {
				peer, err = verifiedPeer(c)
				continue
			}
		}
		peer, err = flow.configure(context.Background(), action)
		if err != nil {
			reportFailure(err)
			return
		}
	}
}

func reportFailure(err error) {
	if err != nil && !errors.Is(err, context.Canceled) {
		message, _ := recoveryOptions(err)
		platform.Notice(message, "", "")
	}
}

func finishSelection(err error) {
	reportFailure(err)
	platform.FinishSelection()
}

func run() {
	controller := remote.New(platform.FileStore{Account: "remote"}, platform.Discover, platform.Text("app_name"))
	var pairing sync.Mutex
	flow := pairingFlow{
		notice: platform.Notice,
		reset:  func() error { return stagingVault().restart() },
		setup:  func(ctx context.Context) (remote.Peer, error) { return setup(ctx, controller) },
	}
	files := &movies{report: finishSelection, startup: platform.BeginLaunch}
	files.prepare = func(ctx context.Context) error {
		pairing.Lock()
		defer pairing.Unlock()
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if _, err := controller.Paired(); err == nil {
			return nil
		}
		_, err := flow.configure(ctx, "retry")
		return err
	}
	files.recover = func(ctx context.Context, err error) error {
		pairing.Lock()
		defer pairing.Unlock()
		return flow.recover(ctx, err)
	}
	files.launch = func(ctx context.Context, f *os.File, initial os.FileInfo) (playback, error) {
		return files.send(ctx, controller, f, initial)
	}
	defer files.stop()
	for {
		selection := platform.Next()
		if selection == "" {
			go func() {
				defer platform.FinishSelection()
				pairing.Lock()
				defer pairing.Unlock()
				flow.showSetup(controller)
			}()
			continue
		}
		var urls []*url.URL
		for value := range strings.SplitSeq(selection, "\n") {
			uri, err := url.Parse(value)
			if err != nil {
				urls = nil
				break
			}
			urls = append(urls, uri)
		}
		if err := files.OpenMovies(context.Background(), urls...); err != nil {
			finishSelection(err)
		}
	}
}

func main() {
	runtime.LockOSThread()
	platform.Run(run)
}
