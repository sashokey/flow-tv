package main

import (
	"context"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"flowtv/mac/internal/platform"
	"flowtv/mac/internal/remote"
)

func movie(t *testing.T) *url.URL {
	p := filepath.Join(t.TempDir(), "one film ミ #.mkv")
	if e := os.WriteFile(p, []byte("selection"), 0600); e != nil {
		t.Fatal(e)
	}
	return &url.URL{Scheme: "file", Path: p}
}
func TestInvalidSelectionNeverStartsSession(t *testing.T) {
	m := &movies{launch: func(context.Context, *os.File, os.FileInfo) (playback, error) {
		t.Fatal("opened invalid file")
		return nil, errInvalidFile
	}}
	for _, uri := range []*url.URL{nil, {Scheme: "https", Host: "example.invalid", Path: "/x"}, {Scheme: "file", Path: t.TempDir()}, {Scheme: "file", Host: "foreign", Path: "/x"}, {Scheme: "file", Path: "relative"}, {Scheme: "file", Path: "/missing.mkv"}} {
		if m.OpenMovies(context.Background(), uri) == nil {
			t.Fatal("invalid selection")
		}
	}
}
func TestInvalidQueueRejectsWholeSelection(t *testing.T) {
	valid, invalid := movie(t), movie(t)
	invalid.Path = filepath.Join(filepath.Dir(invalid.Path), "notes.txt")
	if err := os.WriteFile(invalid.Path, []byte("notes"), 0600); err != nil {
		t.Fatal(err)
	}
	m := &movies{launch: func(context.Context, *os.File, os.FileInfo) (playback, error) {
		t.Fatal("unexpected launch")
		return nil, errInvalidFile
	}}
	for _, queue := range [][]*url.URL{nil, {valid, nil}, {valid, invalid}, {valid, {Scheme: "file", Path: t.TempDir()}}} {
		if err := m.OpenMovies(t.Context(), queue...); !errors.Is(err, errInvalidFile) {
			t.Fatal("accepted invalid queue", err)
		}
	}
}

func TestActionExitKeepsServerAlive(t *testing.T) {
	var session context.Context
	m := &movies{launch: func(ctx context.Context, f *os.File, _ os.FileInfo) (playback, error) {
		session = ctx
		return &endedPlayback{}, f.Close()
	}}
	defer m.stop()
	if err := m.OpenMovies(context.Background(), movie(t)); err != nil {
		t.Fatal(err)
	}
	if session.Err() != nil {
		t.Fatal("released at action return")
	}
}

func TestLaunchPanelLifetime(t *testing.T) {
	for _, outcome := range []string{"playing", "cancelled", "failed"} {
		t.Run(outcome, func(t *testing.T) {
			uri := movie(t)
			var started, ended, played int
			var cancelLaunch context.CancelFunc
			m := &movies{startup: func(ctx context.Context, cancel context.CancelFunc, name string) (context.Context, func()) {
				started++
				if name != filepath.Base(uri.Path) {
					t.Fatal("panel should show only the filename")
				}
				cancelLaunch = cancel
				return ctx, func() { ended++ }
			}}
			defer m.stop()
			m.prepare = func(ctx context.Context) error {
				if started != 1 || ended != 0 {
					t.Fatal("no progress during preparation")
				}
				if outcome == "cancelled" {
					cancelLaunch()
				}
				if outcome == "failed" {
					return remote.ErrConnection
				}
				return nil
			}
			m.launch = func(ctx context.Context, file *os.File, initial os.FileInfo) (playback, error) {
				if ended != 0 {
					t.Fatal("hidden before receiver acknowledgment")
				}
				played++
				return &endedPlayback{}, file.Close()
			}
			err := m.OpenMovies(context.Background(), uri)
			if ended != 1 || started != 1 {
				t.Fatal("orphaned panel")
			}
			switch outcome {
			case "playing":
				if err != nil || played != 1 {
					t.Fatal(err)
				}
			case "cancelled":
				if !errors.Is(err, context.Canceled) || played != 0 {
					t.Fatal("ignored cancel")
				}
			case "failed":
				if !errors.Is(err, remote.ErrConnection) || played != 0 {
					t.Fatal("lost error")
				}
			}
		})
	}
}

func TestStartupStages(t *testing.T) {
	for _, step := range []struct {
		requested bool
		sent      int64
		want      platform.Key
	}{
		{false, 0, "opening_player"},
		{true, 0, "tv_connected"},
		{true, 65536, "sending_video"},
	} {
		if key := startupStage(step.requested, step.sent); key != step.want {
			t.Fatal("wrong progress", key)
		}
	}
}

type endedPlayback struct {
	opened, done chan struct{}
	closes       int
	ended        bool
}

func (s *endedPlayback) Ended() bool                          { return s.ended }
func (s *endedPlayback) Opened() <-chan struct{}              { return s.opened }
func (s *endedPlayback) Done() <-chan struct{}                { return s.done }
func (s *endedPlayback) Startup() (bool, int64)               { return true, 0 }
func (s *endedPlayback) OpeningStatus() (bool, time.Duration) { return false, 0 }
func (s *endedPlayback) Close() error                         { s.closes++; return nil }

func TestCompletedPlaybackIsNotRetried(t *testing.T) {
	for _, step := range []struct {
		opened, canceled bool
		want             error
		closes           int
	}{
		{true, false, nil, 0},
		{false, false, errLaunch, 1},
		{true, true, context.Canceled, 1},
		{false, true, context.Canceled, 1},
	} {
		ctx, cancel := context.WithCancel(context.Background())
		if step.canceled {
			cancel()
		}
		s := &endedPlayback{opened: make(chan struct{}), done: make(chan struct{})}
		if step.opened {
			close(s.opened)
		}
		close(s.done)
		for i := 0; i < 64; i++ {
			got := awaitPlayback(ctx, s)
			if !errors.Is(got, step.want) || s.closes != (i+1)*step.closes {
				cancel()
				t.Fatal("terminal event changed playback outcome", step, got, s.closes)
			}
		}
		cancel()
	}
}
func TestSecondLaunchRevokesFirst(t *testing.T) {
	var calls []context.Context
	m := &movies{launch: func(ctx context.Context, f *os.File, _ os.FileInfo) (playback, error) {
		defer func() {
			if err := f.Close(); err != nil {
				t.Error(err)
			}
		}()
		if len(calls) > 0 && calls[0].Err() == nil {
			t.Fatal("overlap")
		}
		calls = append(calls, ctx)
		return &endedPlayback{}, nil
	}}
	defer m.stop()
	for i := 0; i < 2; i++ {
		if e := m.OpenMovies(context.Background(), movie(t)); e != nil {
			t.Fatal(e)
		}
	}
	if len(calls) != 2 || calls[1].Err() != nil {
		t.Fatal("wrong session")
	}
}
func TestCanceledOpen(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Nanosecond)
	defer cancel()
	<-ctx.Done()
	m := &movies{launch: func(context.Context, *os.File, os.FileInfo) (playback, error) {
		t.Fatal("canceled selection")
		return nil, context.Canceled
	}}
	if m.OpenMovies(ctx, movie(t)) == nil {
		t.Fatal("ignored cancellation")
	}
}
func TestFailedEnrollmentNotSaved(t *testing.T) {
	store := new(memoryKey)
	trial := newPendingVault(store, new(memoryKey))
	if trial.Save([]byte{1}) != nil || store.writes != 0 {
		t.Fatal("premature save")
	}
	if e := trial.commit(); e != nil || store.writes != 1 {
		t.Fatal("not saved")
	}
}
func TestMetadataWhilePairing(t *testing.T) {
	uri := movie(t)
	launched := false
	m := &movies{prepare: func(context.Context) error {
		return os.Chmod(uri.Path, 0400)
	}, launch: func(_ context.Context, file *os.File, _ os.FileInfo) (playback, error) {
		launched = true
		return &endedPlayback{}, file.Close()
	}}
	defer m.stop()
	if err := m.OpenMovies(context.Background(), uri); err != nil || !launched {
		t.Fatal("metadata prevented playback", err)
	}
}

func TestFileChangedWhilePairing(t *testing.T) {
	for _, replace := range []bool{false, true} {
		uri := movie(t)
		m := &movies{prepare: func(context.Context) error {
			if replace {
				if e := os.Rename(uri.Path, uri.Path+".original"); e != nil {
					return e
				}
			}
			return os.WriteFile(uri.Path, []byte("different"), 0600)
		}, launch: func(context.Context, *os.File, os.FileInfo) (playback, error) {
			t.Fatal("served replacement")
			return nil, errInvalidFile
		}}
		if e := m.OpenMovies(context.Background(), uri); !errors.Is(e, errInvalidFile) {
			t.Fatal("missed changed file")
		}
	}
}
func TestPendingSelectionSuperseded(t *testing.T) {
	uri := movie(t)
	first := make(chan struct{})
	unblock := make(chan struct{})
	calls := make(chan string, 2)
	done := make(chan error, 2)
	var count atomic.Int32
	m := &movies{report: func(err error) { done <- err }, prepare: func(ctx context.Context) error {
		if count.Add(1) == 1 {
			close(first)
			<-unblock
		}
		return nil
	}, launch: func(ctx context.Context, f *os.File, _ os.FileInfo) (playback, error) {
		defer func() {
			if err := f.Close(); err != nil {
				t.Error(err)
			}
		}()
		calls <- f.Name()
		return &endedPlayback{}, nil
	}}
	defer m.stop()
	if err := m.OpenMovies(context.Background(), uri); err != nil {
		t.Fatal(err)
	}
	<-first
	latest := movie(t)
	if err := m.OpenMovies(context.Background(), latest); err != nil {
		t.Fatal(err)
	}
	select {
	case name := <-calls:
		if name != latest.Path {
			t.Fatal("wrong client")
		}
	case <-time.After(time.Second):
		t.Fatal("overlap stalled")
	}
	close(unblock)
	a, b := <-done, <-done
	if !((a == nil && errors.Is(b, context.Canceled)) || (errors.Is(a, context.Canceled) && b == nil)) || len(calls) != 0 {
		t.Fatal("late first launch")
	}
}
func TestSameSelectionRepeated(t *testing.T) {
	uri := movie(t)
	var n int
	m := &movies{launch: func(ctx context.Context, f *os.File, _ os.FileInfo) (playback, error) {
		n++
		return &endedPlayback{}, f.Close()
	}}
	defer m.stop()
	for range 2 {
		if e := m.OpenMovies(context.Background(), uri); e != nil {
			t.Fatal(e)
		}
	}
	if n != 2 {
		t.Fatal("discarded genuine repeated selection")
	}
}

func TestMovieResumesOnlyAfterConfirmedRepair(t *testing.T) {
	for _, outcome := range []string{"confirmed", "declined", "changed", "superseded"} {
		t.Run(outcome, func(t *testing.T) {
			uri := movie(t)
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			launches := 0
			m := &movies{launch: func(ctx context.Context, file *os.File, initial os.FileInfo) (playback, error) {
				launches++
				if launches == 1 {
					return nil, errors.Join(remote.ErrUnpaired, file.Close())
				}
				if file.Name() != uri.Path || !unchanged(file, initial) {
					t.Fatal("resumed the wrong movie")
				}
				return &endedPlayback{}, file.Close()
			}}
			defer m.stop()
			m.recover = func(ctx context.Context, problem error) error {
				if !errors.Is(problem, remote.ErrUnpaired) || launches != 1 {
					t.Fatal("unexpected repair")
				}
				switch outcome {
				case "declined":
					return context.Canceled
				case "changed":
					return os.WriteFile(uri.Path, []byte("replaced"), 0600)
				case "superseded":
					cancel()
				}
				return nil
			}
			err := m.OpenMovies(ctx, uri)
			switch outcome {
			case "confirmed":
				if err != nil || launches != 2 {
					t.Fatal("did not resume the original selection", err)
				}
			case "changed":
				if !errors.Is(err, errInvalidFile) || launches != 1 {
					t.Fatal("played a changed movie", err)
				}
			default:
				if !errors.Is(err, context.Canceled) || launches != 1 {
					t.Fatal("replayed a cancelled movie", err)
				}
			}
		})
	}
}
func TestCanceledPairingClosesSelectedFile(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	m := &movies{prepare: func(context.Context) error { cancel(); return nil },
		launch: func(context.Context, *os.File, os.FileInfo) (playback, error) {
			t.Fatal("sent canceled selection")
			return nil, context.Canceled
		}}
	if e := m.OpenMovies(ctx, movie(t)); !errors.Is(e, context.Canceled) {
		t.Fatal("missed cancellation")
	}
}
func TestEnrollmentCanResumeAfterInterruptedLaunch(t *testing.T) {
	ready := new(memoryKey)
	pending := new(memoryKey)
	first := newPendingVault(ready, pending)
	if err := first.Save([]byte{7, 9, 13}); err != nil {
		t.Fatal(err)
	}
	if ready.writes != 0 {
		t.Fatal("premature active pairing")
	}
	first.close()
	again := newPendingVault(ready, pending)
	defer again.close()
	data, err := again.Load()
	if err != nil || len(data) != 3 || data[2] != 13 {
		t.Fatal("lost verified remote pairing")
	}
	if err = again.commit(); err != nil || ready.writes != 1 || ready.data[0] != 7 {
		t.Fatal("did not commit after verified challenge")
	}
	if len(pending.data) > 0 {
		t.Fatal("stale pending identity")
	}
}
func (m *memoryKey) Forget() error { clear(m.data); m.data = nil; return nil }
func TestRepairDiscardsOnlyPending(t *testing.T) {
	ready := &memoryKey{data: []byte{5}}
	draft := &memoryKey{data: []byte{9}}
	trial := newPendingVault(ready, draft)
	if _, e := trial.Load(); e != nil {
		t.Fatal(e)
	}
	if trial.restart() != nil {
		t.Fatal("reset failed")
	}
	if _, e := trial.Load(); e == nil || ready.data[0] != 5 {
		t.Fatal("old checkpoint restored or active binding lost")
	}
	if trial.Save([]byte{7}) != nil || ready.data[0] != 5 {
		t.Fatal("premature replacement")
	}
	if trial.commit() != nil || ready.data[0] != 7 {
		t.Fatal("replacement failed")
	}
}

func TestSelectionAdvancesOnlyAtNaturalEnd(t *testing.T) {
	for _, outcome := range []string{"ended", "stop", "failure", "replacement", "changed"} {
		t.Run(outcome, func(t *testing.T) {
			first, second, other := movie(t), movie(t), movie(t)
			played := make(chan string, 3)
			reported := make(chan error, 2)
			done := make(chan struct{})
			m := &movies{report: func(err error) { reported <- err }}
			defer m.stop()
			m.launch = func(ctx context.Context, file *os.File, initial os.FileInfo) (playback, error) {
				played <- file.Name()
				if file.Name() == first.Path && outcome == "failure" {
					return nil, errors.Join(errLaunch, file.Close())
				}
				return &endedPlayback{done: done, ended: outcome != "stop"}, file.Close()
			}
			if err := m.OpenMovies(t.Context(), first, second); err != nil {
				t.Fatal(err)
			}
			expect := func(path string) {
				t.Helper()
				select {
				case name := <-played:
					if name != path {
						t.Fatal("wrong selection")
					}
				case <-time.After(2 * time.Second):
					t.Fatal("missing launch")
				}
			}
			result := func() error {
				t.Helper()
				select {
				case err := <-reported:
					return err
				case <-time.After(2 * time.Second):
					t.Fatal("selection not released")
				}
				return nil
			}
			expect(first.Path)
			switch outcome {
			case "replacement":
				if err := m.OpenMovies(t.Context(), other); err != nil {
					t.Fatal(err)
				}
				expect(other.Path)
			case "changed":
				if err := os.WriteFile(second.Path, []byte("replacement"), 0600); err != nil {
					t.Fatal(err)
				}
			}
			close(done)
			err := result()
			switch outcome {
			case "ended":
				if err != nil {
					t.Fatal(err)
				}
				expect(second.Path)
			case "changed":
				if !errors.Is(err, errInvalidFile) {
					t.Fatal("played replaced file", err)
				}
			case "failure":
				if !errors.Is(err, errLaunch) {
					t.Fatal("lost launch failure", err)
				}
			case "replacement":
				if !errors.Is(errors.Join(err, result()), context.Canceled) {
					t.Fatal("previous selection still active")
				}
			default:
				if err != nil {
					t.Fatal(err)
				}
			}
			if len(played) > 0 {
				t.Fatal("extra launch")
			}
		})
	}
}
