package platform

import (
	"context"
	"net/netip"
	"testing"
)

func TestDiscoveryRejectsForeignAndMalformed(t *testing.T) {
	network := netip.MustParsePrefix("192.168.10.0/24")
	rows := []service{
		{"wrong", "192.168.11.4", 6466}, {"public", "203.0.113.1", 6466},
		{"bad", "192.168.10.20", 65535}, {"bad", "not an ip", 6466},
		{"screen", "192.168.10.21", 6466}, {"screen", "192.168.10.21", 6466},
		{"screen", "192.168.10.22", 6466},
	}
	devices := candidates(rows, []netip.Prefix{network})
	if len(devices) != 2 || devices[0].Pairing.String() != "192.168.10.21:6467" || devices[1].Control.Port() != 6466 {
		t.Fatal("wrong candidates")
	}
}
func TestCanceledDiscovery(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := Discover(ctx); err != context.Canceled {
		t.Fatal("did not cancel")
	}
}
func TestUnscopedStoreRejected(t *testing.T) {
	if (FileStore{}).Save(nil) == nil {
		t.Fatal("empty record")
	}
	if _, err := (FileStore{}).Load(); err == nil {
		t.Fatal("unscoped read")
	}
}
