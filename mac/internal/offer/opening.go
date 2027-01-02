package offer

import (
	"sync"
	"time"
)

const startupBudget = 45 * time.Second

type playbackStart struct {
	mu      sync.Mutex
	expires time.Time
	startBy time.Time
	opened  chan struct{}
	expired bool
	stopped bool
}

func newPlaybackStart(expires time.Time) *playbackStart {
	return &playbackStart{expires: expires, opened: make(chan struct{})}
}

func (p *playbackStart) admission(now time.Time, wall int64) bool {
	if !now.Before(p.expires) || wall >= p.expires.UnixMilli() {
		p.expired = true
	}
	return !p.expired && !p.stopped
}

func (p *playbackStart) metadataBudget() int64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	now := time.Now()
	if !p.admission(now, now.UnixMilli()) {
		return 0
	}
	if p.startBy.IsZero() {
		return startupBudget.Milliseconds()
	}
	return max(0, p.startBy.Sub(now).Milliseconds())
}

func (p *playbackStart) metadataSent() {
	p.mu.Lock()
	defer p.mu.Unlock()
	now := time.Now()
	if p.startBy.IsZero() && p.admission(now, now.UnixMilli()) {
		p.startBy = now.Add(startupBudget)
	}
}

func (p *playbackStart) connected() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return !p.startBy.IsZero()
}

func (p *playbackStart) acknowledge() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stopped {
		return false
	}
	select {
	case <-p.opened:
		return true
	default:
	}
	if !time.Now().Before(p.startBy) {
		return false
	}
	close(p.opened)
	return true
}

func (p *playbackStart) stop(ended bool) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stopped {
		return false
	}
	if ended {
		select {
		case <-p.opened:
		default:
			return false
		}
	}
	p.stopped = true
	return true
}

func (p *playbackStart) status() (bool, time.Duration) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stopped {
		return false, 0
	}
	select {
	case <-p.opened:
		return true, 0
	default:
	}
	if !p.startBy.IsZero() {
		return false, time.Until(p.startBy)
	}
	now := time.Now()
	if !p.admission(now, now.UnixMilli()) {
		return false, 0
	}
	return false, p.expires.Sub(now)
}
