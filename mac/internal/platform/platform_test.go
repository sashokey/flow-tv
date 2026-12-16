package platform

import (
	"context"
	"errors"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func TestLocalizedText(t *testing.T) {
	if os.Getenv("FLOW_TEXT_PROTOTYPE") == "1" {
		if Text("app_name") != "Flow TV" || PairedWith("TV 100%") != "Paired with TV 100%" ||
			DevicesFound(1) != "1 TV found" || DevicesFound(2) != "2 TVs found" {
			t.Fatal("incorrect localized text")
		}
		return
	}
	root := t.TempDir()
	resources := filepath.Join(root, "mac", "app")
	generate := exec.Command("python3", "-B", "-Werror", "../../../scripts/localize.py", "--out", root)
	if report, err := generate.CombinedOutput(); err != nil {
		t.Fatal(err, string(report))
	}
	binary, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(filepath.Join(resources, "en.lproj"), filepath.Join(root, "en.lproj")); err != nil {
		t.Fatal(err)
	}
	prototype := filepath.Join(root, "localization")
	if err := os.Link(binary, prototype); err != nil {
		t.Fatal(err)
	}
	test := exec.Command(prototype, "-test.run=^TestLocalizedText$")
	test.Env = append(os.Environ(), "FLOW_TEXT_PROTOTYPE=1")
	if report, err := test.CombinedOutput(); err != nil {
		t.Fatal(err, string(report))
	}
}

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
	if _, err := Discover(ctx); !errors.Is(err, context.Canceled) {
		t.Fatal("did not cancel")
	}
}

func TestLaunchStopsReportingOnCancellation(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	var seen []Key
	ctx = withProgress(ctx, func(key Key, bytes int64) {
		seen = append(seen, key)
	})
	Progress(ctx, "finding_tv", 0)
	cancel()
	Progress(ctx, "opening_player", 0)
	if len(seen) != 1 || seen[0] != "finding_tv" {
		t.Fatal("cancelled launch updated the panel")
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
