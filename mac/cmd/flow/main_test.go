package main

import (
	"bytes"
	"errors"
	"testing"

	"flowtv/mac/internal/platform"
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
