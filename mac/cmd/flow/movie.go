package main

import (
	"context"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"sync"
	"syscall"
	"time"

	"flowtv/mac/internal/offer"
	"flowtv/mac/internal/platform"
	"flowtv/mac/internal/remote"
)

type movies struct {
	startup func(context.Context, context.CancelFunc, string) (context.Context, func())
	mu      sync.Mutex
	prepare func(context.Context) error
	recover func(context.Context, error) error
	report  func(error)
	cancel  context.CancelFunc
	launch  func(context.Context, *os.File, os.FileInfo) error
}

func startupStage(requested bool, sent int64) platform.Key {
	if sent > 0 {
		return "sending_video"
	}
	if requested {
		return "tv_connected"
	}
	return "opening_player"
}

var errInvalidFile = errors.New("source_invalid")

func (m *movies) stop() {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cancel != nil {
		m.cancel()
		m.cancel = nil
	}
}
func (m *movies) OpenMovie(ctx context.Context, u *url.URL) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if u == nil || u.Scheme != "file" || u.Host != "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || !filepath.IsAbs(u.Path) {
		return errInvalidFile
	}
	f, e := openSource(u.Path)
	if e != nil {
		return errInvalidFile
	}
	info, e := f.Stat()
	var fs syscall.Statfs_t
	if e != nil || !info.Mode().IsRegular() || syscall.Fstatfs(int(f.Fd()), &fs) != nil || fs.Flags&platform.LocalMount == 0 {
		return errors.Join(errInvalidFile, f.Close())
	}
	m.mu.Lock()
	if m.cancel != nil {
		m.cancel()
	}
	current, cancel := context.WithCancel(ctx)
	m.cancel = cancel
	var dismiss func()
	if m.startup != nil {
		current, dismiss = m.startup(current, cancel, filepath.Base(f.Name()))
	}
	m.mu.Unlock()
	start := func() error {
		if dismiss != nil {
			defer dismiss()
		}
		if m.prepare != nil {
			if err := m.prepare(current); err != nil {
				cancel()
				return errors.Join(err, f.Close())
			}
		}
		err := m.play(current, f, info)
		if err != nil {
			cancel()
		}
		return err
	}
	if m.report == nil {
		return start()
	}
	go func() { m.report(start()) }()
	return nil
}

func openSource(path string) (*os.File, error) {
	return os.OpenFile(path, os.O_RDONLY|syscall.O_NONBLOCK|syscall.O_NOFOLLOW, 0)
}

func (m *movies) play(ctx context.Context, file *os.File, initial os.FileInfo) error {
	path := file.Name()
	for {
		if err := ctx.Err(); err != nil {
			return errors.Join(err, file.Close())
		}
		if !unchanged(file, initial) {
			return errors.Join(errInvalidFile, file.Close())
		}
		err := m.launch(ctx, file, initial)
		if err == nil || m.recover == nil || errors.Is(err, errInvalidFile) || errors.Is(err, context.Canceled) {
			return err
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		platform.Progress(ctx, "", 0)
		if err = m.recover(ctx, err); err != nil {
			return err
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		file, err = openSource(path)
		if err != nil {
			return errInvalidFile
		}
	}
}

func unchanged(f *os.File, initial os.FileInfo) bool {
	current, e := os.Stat(f.Name())
	if e != nil || !os.SameFile(initial, current) {
		return false
	}
	opened, e := f.Stat()
	if e != nil || !os.SameFile(initial, opened) {
		return false
	}
	a, first := initial.Sys().(*syscall.Stat_t)
	b, second := current.Sys().(*syscall.Stat_t)
	if !first || !second || a == nil || b == nil {
		return false
	}
	return a.Size == b.Size && a.Mtimespec == b.Mtimespec && a.Ctimespec == b.Ctimespec
}
func (m *movies) publish(ctx context.Context, session *offer.Session, control *remote.Control) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if ctx.Err() != nil {
		return ctx.Err()
	}
	return session.Publish(control.Send)
}
func (m *movies) send(ctx context.Context, c *remote.Controller, file *os.File, initial os.FileInfo) (failure error) {
	peer, e := c.Paired()
	if e != nil {
		return errors.Join(remote.ErrUnpaired, file.Close())
	}
	key, e := loadSigningKey(platform.FileStore{Account: "signing"})
	if e != nil {
		return errors.Join(remote.ErrUnpaired, file.Close())
	}
	control, e := c.Connect(ctx, peer)
	if e != nil {
		return errors.Join(e, file.Close())
	}
	defer func() { failure = control.Finish(failure) }()
	platform.Progress(ctx, "preparing_video", 0)
	session, e := offer.Start(ctx, file, control, key, initial)
	if e != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return errInvalidFile
	}
	platform.Progress(ctx, "opening_player", 0)
	if e = m.publish(ctx, session, control); e != nil {
		return errors.Join(e, session.Close())
	}
	return awaitPlayback(ctx, session)
}

type playbackSession interface {
	OpeningStatus() (bool, time.Duration)
	Startup() (bool, int64)
	Opened() <-chan struct{}
	Done() <-chan struct{}
	Close() error
}

func awaitPlayback(ctx context.Context, session playbackSession) error {
	_, remaining := session.OpeningStatus()
	deadline := time.NewTimer(remaining)
	defer deadline.Stop()
	poll := time.NewTicker(150 * time.Millisecond)
	defer poll.Stop()
	var requested bool
	var sent int64
waiting:
	for {
		select {
		case <-ctx.Done():
			break waiting
		case <-session.Opened():
			break waiting
		case <-session.Done():
			break waiting
		case <-deadline.C:
			opened, left := session.OpeningStatus()
			if opened || left <= 0 {
				break waiting
			}
			deadline.Reset(left)
		case <-poll.C:
			seen, n := session.Startup()
			if seen != requested || n != sent {
				requested, sent = seen, n
				platform.Progress(ctx, startupStage(seen, n), n)
			}
		}
	}
	if err := ctx.Err(); err != nil {
		return errors.Join(err, session.Close())
	}
	select {
	case <-session.Opened():
	default:
		return errors.Join(errLaunch, session.Close())
	}
	select {
	case <-session.Done():
		return nil
	default:
	}
	release := platform.KeepAwake()
	go func() { <-session.Done(); release() }()
	return nil
}

type temporaryStore interface {
	remote.Vault
	Forget() error
}
type pendingVault struct {
	vault      remote.Vault
	checkpoint temporaryStore
	data       []byte
}

func newPendingVault(store remote.Vault, pending temporaryStore) *pendingVault {
	return &pendingVault{vault: store, checkpoint: pending}
}
func (v *pendingVault) Save(data []byte) error {
	if e := v.checkpoint.Save(data); e != nil {
		return e
	}
	v.close()
	v.data = append([]byte(nil), data...)
	return nil
}
func (v *pendingVault) Load() ([]byte, error) {
	if len(v.data) == 0 {
		b, e := v.checkpoint.Load()
		if e != nil {
			return nil, e
		}
		v.data = b
	}
	return append([]byte(nil), v.data...), nil
}
func (v *pendingVault) close() { clear(v.data); v.data = nil }
func (v *pendingVault) restart() error {
	v.close()
	return v.checkpoint.Forget()
}
func (v *pendingVault) commit() error {
	if len(v.data) == 0 {
		return remote.ErrUnpaired
	}
	if e := v.vault.Save(v.data); e != nil {
		return e
	}
	return v.checkpoint.Forget()
}
