package platform

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"syscall"
)

type FileStore struct{ Account string }

var ErrNotFound = errors.New("identity_missing")
var errStorage = errors.New("identity_unavailable")

const recordLimit = 16384

func isPrivate(info os.FileInfo, mode os.FileMode) bool {
	st, ok := info.Sys().(*syscall.Stat_t)
	return ok && st != nil && st.Uid == uint32(os.Geteuid()) && info.Mode().Perm() == mode
}

func (s FileStore) path() (string, error) {
	switch s.Account {
	case "signing", "remote", "pending-remote":
	default:
		return "", errStorage
	}
	root, e := os.UserConfigDir()
	if e != nil {
		return "", e
	}
	dir := filepath.Join(root, "Flow TV")
	if e = os.Mkdir(dir, 0700); e != nil && !errors.Is(e, os.ErrExist) {
		return "", e
	}
	info, e := os.Lstat(dir)
	if e != nil || !info.IsDir() || !isPrivate(info, 0700) {
		return "", errStorage
	}
	return filepath.Join(dir, s.Account), nil
}

func privateFile(info os.FileInfo) bool {
	st, ok := info.Sys().(*syscall.Stat_t)
	return ok && st != nil && st.Nlink == 1 && info.Mode().IsRegular() && isPrivate(info, 0600) && info.Size() > 0 && info.Size() <= recordLimit
}

func (s FileStore) Load() (result []byte, failure error) {
	path, e := s.path()
	if e != nil {
		return nil, e
	}
	f, e := os.OpenFile(path, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if errors.Is(e, os.ErrNotExist) {
		return nil, ErrNotFound
	}
	if e != nil {
		return nil, errStorage
	}
	defer func() {
		if err := f.Close(); err != nil {
			clear(result)
			result = nil
			failure = errStorage
		}
	}()
	info, e := f.Stat()
	if e != nil || !privateFile(info) {
		return nil, errStorage
	}
	data, e := io.ReadAll(io.LimitReader(f, recordLimit+1))
	if e != nil || int64(len(data)) != info.Size() {
		clear(data)
		return nil, errStorage
	}
	return data, nil
}

func (s FileStore) Save(value []byte) (failure error) {
	if len(value) == 0 || len(value) > recordLimit {
		return errStorage
	}
	path, e := s.path()
	if e != nil {
		return e
	}
	info, e := os.Lstat(path)
	if e == nil && !privateFile(info) || e != nil && !errors.Is(e, os.ErrNotExist) {
		return errStorage
	}
	temp, e := os.CreateTemp(filepath.Dir(path), ".pair-*")
	if e != nil {
		return e
	}
	defer func() {
		if failure != nil {
			if err := os.Remove(temp.Name()); err != nil && !errors.Is(err, os.ErrNotExist) {
				failure = errors.Join(failure, err)
			}
		}
	}()
	if _, e = temp.Write(value); e == nil {
		e = temp.Sync()
	}
	if closeErr := temp.Close(); e == nil {
		e = closeErr
	}
	if e != nil {
		return e
	}
	return os.Rename(temp.Name(), path)
}

func (s FileStore) Forget() error {
	if s.Account != "pending-remote" {
		return errStorage
	}
	path, e := s.path()
	if e != nil {
		return e
	}
	info, e := os.Lstat(path)
	if errors.Is(e, os.ErrNotExist) {
		return nil
	}
	if e != nil || !privateFile(info) {
		return errStorage
	}
	return os.Remove(path)
}
