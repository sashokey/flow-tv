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
		selected, err = platform.Select(items)
		if err != nil {
			return remote.Peer{}, err
		}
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

func showSetup(c *remote.Controller) {
	peer, err := c.Paired()
	fresh := err == nil
	if fresh && !platform.Notice("ready", peer.Name) {
		return
	}
	for {
		if fresh {
			if stagingVault().restart() != nil {
				platform.Notice("pair_failed", "")
				return
			}
		}
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
		paired, e := setup(ctx, c)
		cancel()
		if errors.Is(e, context.Canceled) {
			return
		}
		if e == nil {
			fresh = platform.Notice("ready", paired.Name)
		} else {
			key := platform.Key("pair_failed")
			switch {
			case errors.Is(e, remote.ErrUnavailable):
				key = "no_tv"
			case errors.Is(e, remote.ErrNegotiation):
				key = "remote_failed"
			case errors.Is(e, errLaunch):
				key = "player_unreachable"
			}
			fresh = platform.Notice(key, "")
		}
		if !fresh {
			return
		}
	}
}

func report(err error) {
	switch {
	case err == nil || errors.Is(err, context.Canceled):
		return
	case errors.Is(err, remote.ErrNegotiation):
		platform.Notice("remote_failed", "")
	case errors.Is(err, errLaunch):
		platform.Notice("player_unreachable", "")
	case errors.Is(err, errInvalidFile):
		platform.Notice("source_invalid", "")
	case errors.Is(err, remote.ErrUnpaired):
		platform.Notice("pair_failed", "")
	default:
		platform.Notice("no_tv", "")
	}
}

func finishSelection(err error) {
	report(err)
	platform.FinishSelection()
}

func run() {
	controller := remote.New(platform.FileStore{Account: "remote"}, platform.Discover, platform.Text("app_name"))
	var pairing sync.Mutex
	files := &movies{report: finishSelection}
	files.prepare = func(ctx context.Context) error {
		pairing.Lock()
		defer pairing.Unlock()
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if _, err := controller.Paired(); err == nil {
			return nil
		}
		setupCtx, cancel := context.WithTimeout(ctx, 3*time.Minute)
		defer cancel()
		_, err := setup(setupCtx, controller)
		return err
	}
	files.launch = func(ctx context.Context, f *os.File, initial os.FileInfo) error {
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
				showSetup(controller)
			}()
			continue
		}
		uri, err := url.Parse(selection)
		if err != nil {
			finishSelection(errInvalidFile)
			continue
		}
		if err := files.OpenMovie(context.Background(), uri); err != nil {
			finishSelection(err)
		}
	}
}

func main() {
	runtime.LockOSThread()
	platform.Run(run)
}
