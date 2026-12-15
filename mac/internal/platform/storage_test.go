package platform

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestPersistAndRecover(t *testing.T) {
	base := t.TempDir()
	t.Setenv("HOME", base)
	dir := filepath.Join(base, "Library", "Application Support")
	if e := os.MkdirAll(dir, 0700); e != nil {
		t.Fatal(e)
	}
	for _, name := range []string{"remote", "pending-remote", "signing"} {
		vault := FileStore{Account: name}
		if _, e := vault.Load(); !errors.Is(e, ErrNotFound) {
			t.Fatal("missing record")
		}
		for _, data := range [][]byte{{1, 2, 3}, {4, 5, 6}} {
			if e := vault.Save(data); e != nil {
				t.Fatal(e)
			}
			fresh := FileStore{Account: name}
			got, e := fresh.Load()
			if e != nil || !bytes.Equal(got, data) {
				t.Fatal("round trip")
			}
		}
		path := filepath.Join(dir, "Flow TV", name)
		for p, mode := range map[string]os.FileMode{filepath.Dir(path): 0700, path: 0600} {
			info, e := os.Stat(p)
			if e != nil || info.Mode().Perm() != mode {
				t.Fatal("permissions")
			}
		}
		if name == "pending-remote" {
			if vault.Forget() != nil {
				t.Fatal("temporary record retained")
			}
			if _, e := vault.Load(); !errors.Is(e, ErrNotFound) {
				t.Fatal("forget")
			}
		} else if vault.Forget() == nil {
			t.Fatal("permanent record removed")
		}
	}
}
func TestStoreRejectsUnsafePath(t *testing.T) {
	base := t.TempDir()
	t.Setenv("HOME", base)
	dir := filepath.Join(base, "Library", "Application Support", "Flow TV")
	if e := os.MkdirAll(dir, 0700); e != nil {
		t.Fatal(e)
	}
	file := filepath.Join(base, "other")
	if e := os.WriteFile(file, []byte{1}, 0600); e != nil {
		t.Fatal(e)
	}
	if e := os.Symlink(file, filepath.Join(dir, "remote")); e != nil {
		t.Fatal(e)
	}
	for _, name := range []string{"remote", "../other", "another"} {
		v := FileStore{Account: name}
		if v.Save([]byte{9}) == nil {
			t.Fatal("unsafe write")
		}
		if _, e := v.Load(); e == nil {
			t.Fatal("unsafe read")
		}
	}
	if e := os.Chmod(dir, 0755); e != nil {
		t.Fatal(e)
	}
	if (FileStore{Account: "signing"}).Save([]byte{2}) == nil {
		t.Fatal("unsafe directory")
	}
}
