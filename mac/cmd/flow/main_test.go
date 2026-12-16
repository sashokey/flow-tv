package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/json"
	"errors"
	"testing"

	"flowtv/mac/internal/platform"
	"flowtv/mac/internal/remote"
)

type memoryKey struct {
	data    []byte
	problem error
	writes  int
}

func (m *memoryKey) Load() ([]byte, error) {
	if m.problem != nil {
		return nil, m.problem
	}
	if len(m.data) == 0 {
		return nil, platform.ErrNotFound
	}
	return bytes.Clone(m.data), nil
}
func (m *memoryKey) Save(data []byte) error {
	m.writes++
	m.data = bytes.Clone(data)
	return nil
}
func TestSigningIdentity(t *testing.T) {
	store := new(memoryKey)
	first, e := loadSigningKey(store)
	if e != nil {
		t.Fatal(e)
	}
	next, e := loadSigningKey(store)
	if e != nil || !next.Equal(first) || store.writes != 1 {
		t.Fatal("identity replaced")
	}
	store.problem = errors.New("locked")
	if _, e = loadSigningKey(store); e == nil || store.writes != 1 {
		t.Fatal("replaced locked identity")
	}
	store.problem = nil
	store.data = []byte{0}
	if _, e = loadSigningKey(store); e == nil || store.writes != 1 {
		t.Fatal("replaced damaged identity")
	}
}

func TestRecoveryDecisions(t *testing.T) {
	for _, test := range []struct {
		problem error
		message platform.Key
		action  platform.Key
	}{
		{remote.ErrUnpaired, "pair_required", "repair"},
		{remote.ErrInvalidCode, "pair_failed", "repair"},
		{remote.ErrNegotiation, "remote_failed", "retry"},
		{remote.ErrUnavailable, "no_tv", "retry"},
		{remote.ErrConnection, "connection_failed", "retry"},
		{context.DeadlineExceeded, "connection_failed", "retry"},
		{errLaunch, "player_unreachable", "repair"},
		{errInvalidFile, "source_invalid", ""},
	} {
		message, action := recoveryOptions(errors.Join(test.problem, errors.New("cleanup")))
		if message != test.message || action != test.action {
			t.Errorf("%v gave %s / %s", test.problem, message, action)
		}
	}
}

func TestSetupDoesNotAdvertiseAnUnusablePairing(t *testing.T) {
	store := &memoryKey{data: []byte(`{"Peer":{"Name":"TV","ID":[1]},"Certificate":"AQ==","Private":"AQ=="}`)}
	controller := remote.New(store, func(context.Context) ([]remote.TV, error) {
		t.Fatal("discovery with an invalid identity")
		return nil, remote.ErrUnavailable
	}, "test")
	var message, action platform.Key
	flow := pairingFlow{notice: func(key platform.Key, name string, button platform.Key) bool {
		message, action = key, button
		return false
	}}
	flow.showSetup(controller)
	if message != "pair_required" || action != "repair" || store.writes != 0 {
		t.Fatal("unusable pairing reported as ready", message, action)
	}
}

func TestSetupRetriesNetworkWithoutReplacingSavedPair(t *testing.T) {
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	record := struct {
		Peer        remote.Peer
		Certificate []byte
		Private     []byte
	}{remote.Peer{Name: "TV", ID: [32]byte{1}}, []byte{1}, x509.MarshalPKCS1PrivateKey(key)}
	defer clear(record.Private)
	data, err := json.Marshal(record)
	if err != nil {
		t.Fatal(err)
	}
	defer clear(data)
	store := &memoryKey{data: data}
	scans := 0
	controller := remote.New(store, func(context.Context) ([]remote.TV, error) {
		scans++
		return nil, remote.ErrConnection
	}, "test")
	flow := pairingFlow{
		notice: func(key platform.Key, name string, button platform.Key) bool {
			if key != "connection_failed" || name != "" || button != "retry" {
				t.Fatal("temporary connection failure offered a new pairing", key, button)
			}
			return scans == 1
		},
		reset: func() error { t.Fatal("discarded pending pair after network failure"); return nil },
		setup: func(context.Context) (remote.Peer, error) {
			t.Fatal("unexpected code prompt")
			return remote.Peer{}, context.Canceled
		},
	}
	flow.showSetup(controller)
	if scans != 2 || store.writes != 0 {
		t.Fatal("failed to retry the saved pairing")
	}
}

func TestFinderRepairRequiresConsentAndRetriesSetup(t *testing.T) {
	for _, decision := range []string{"repair", "dismiss", "retry", "cancel"} {
		t.Run(decision, func(t *testing.T) {
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			store := &memoryKey{data: []byte{1}}
			draft := &memoryKey{data: []byte{2}}
			attempts := 0
			flow := pairingFlow{
				reset: newPendingVault(store, draft).restart,
				notice: func(key platform.Key, name string, action platform.Key) bool {
					if decision == "cancel" {
						cancel()
					}
					if key == "connection_failed" && action == "retry" {
						return true
					}
					if key != "pair_required" || action != "repair" {
						t.Fatal("wrong recovery dialog")
					}
					return decision != "dismiss"
				},
				setup: func(ctx context.Context) (remote.Peer, error) {
					attempts++
					if len(draft.data) != 0 || store.data[0] != 1 {
						t.Fatal("reset the wrong identity")
					}
					if attempts == 1 {
						return remote.Peer{}, remote.ErrConnection
					}
					if attempts > 2 {
						t.Fatal("unexpected retry")
					}
					return remote.Peer{Name: "TV"}, nil
				},
			}
			problem := remote.ErrUnpaired
			if decision == "retry" {
				problem = remote.ErrConnection
			}
			err := flow.recover(ctx, problem)
			switch decision {
			case "repair":
				if err != nil || attempts != 2 {
					t.Fatal("failed to retry setup", err)
				}
			case "retry":
				if err != nil || attempts != 0 || len(draft.data) == 0 {
					t.Fatal("network retry replaced pairing", err)
				}
			default:
				if !errors.Is(err, context.Canceled) || attempts != 0 || len(draft.data) == 0 {
					t.Fatal("cancelled repair changed state", err)
				}
			}
		})
	}
}
