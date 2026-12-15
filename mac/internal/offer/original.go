package offer

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
)

const sampleSize = 65536

type Window struct {
	Start, End int64
	Offsets    [6]int64
}
type fileID struct {
	device            int32
	inode             uint64
	length            int64
	modified, changed syscall.Timespec
}
type original struct {
	file     *os.File
	identity fileID
	digest   [32]byte
	mime     string
	token    [32]byte
	metadata []byte
}

var errSource = errors.New("source_invalid")
var recent struct {
	sync.Mutex
	identity fileID
	digest   [32]byte
}
var mediaTypes = []string{"video/x-matroska", "video/mp4", "video/webm", "video/quicktime", "video/x-msvideo", "video/mp2t", "video/mpeg"}

func identify(file *os.File) (fileID, error) {
	info, e := file.Stat()
	if e != nil || !info.Mode().IsRegular() {
		return fileID{}, errSource
	}
	current, e := os.Stat(file.Name())
	if e != nil || !os.SameFile(info, current) {
		return fileID{}, errSource
	}
	s, ok := info.Sys().(*syscall.Stat_t)
	if !ok || s == nil {
		return fileID{}, errSource
	}
	return fileID{s.Dev, s.Ino, s.Size, s.Mtimespec, s.Ctimespec}, nil
}

func (o *original) unchanged() bool {
	id, e := identify(o.file)
	return e == nil && id == o.identity
}
func (o *original) checksum(ctx context.Context) error {
	recent.Lock()
	if recent.identity == o.identity {
		o.digest = recent.digest
		recent.Unlock()
		return ctx.Err()
	}
	recent.Unlock()
	h := sha256.New()
	buffer := make([]byte, 1024*1024)
	reader := io.NewSectionReader(o.file, 0, o.identity.length)
	for remaining := o.identity.length; remaining > 0; {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		n, e := io.ReadFull(reader, buffer[:min(int64(len(buffer)), remaining)])
		if e != nil {
			return e
		}
		h.Write(buffer[:n])
		remaining -= int64(n)
	}
	if !o.unchanged() {
		return errSource
	}
	copy(o.digest[:], h.Sum(nil))
	recent.Lock()
	recent.identity, recent.digest = o.identity, o.digest
	recent.Unlock()
	return nil
}

func (w Window) offsets(size int64) ([6]int64, error) {
	if w.Start < 0 || (w.End != 0 && w.End <= w.Start) || (w.End == 0 && w.Start != 0) || size < 6*sampleSize {
		return w.Offsets, errSource
	}
	if w.Offsets == [6]int64{} {
		for i := range w.Offsets {
			w.Offsets[i] = (size - sampleSize) / 5 * int64(i)
		}
		w.Offsets[5] = size - sampleSize
	}
	var next int64
	for _, offset := range w.Offsets {
		if offset < next || offset > size-sampleSize {
			return w.Offsets, errSource
		}
		next = offset + sampleSize
	}
	return w.Offsets, nil
}
func inspect(ctx context.Context, file *os.File, w Window) (*original, error) {
	info, e := file.Stat()
	if e != nil {
		return nil, e
	}
	return inspectSelected(ctx, file, w, info)
}
func inspectSelected(ctx context.Context, file *os.File, w Window, initial os.FileInfo) (*original, error) {
	id, e := identify(file)
	if e != nil || initial == nil {
		return nil, errSource
	}
	st, ok := initial.Sys().(*syscall.Stat_t)
	if !ok || st == nil {
		return nil, errSource
	}
	if id != (fileID{st.Dev, st.Ino, st.Size, st.Mtimespec, st.Ctimespec}) {
		return nil, errSource
	}
	offsets, e := w.offsets(id.length)
	if e != nil {
		return nil, e
	}
	types := map[string]byte{".mkv": 1, ".mp4": 2, ".m4v": 2, ".webm": 3, ".mov": 4, ".avi": 5, ".ts": 6, ".m2ts": 6, ".mpg": 7, ".mpeg": 7}
	kind, ok := types[strings.ToLower(filepath.Ext(file.Name()))]
	if !ok {
		return nil, errSource
	}
	o := &original{file: file, identity: id, mime: mediaTypes[kind-1]}
	if e = o.checksum(ctx); e != nil {
		return nil, e
	}
	rand.Read(o.token[:])
	data := append([]byte(nil), o.digest[:]...)
	for _, n := range []int64{id.length, w.Start, w.End} {
		data = binary.BigEndian.AppendUint64(data, uint64(n))
	}
	data = append(data, kind)
	data = append(data, o.token[:]...)
	buffer := make([]byte, sampleSize)
	for _, offset := range offsets {
		if _, e = file.ReadAt(buffer, offset); e != nil {
			return nil, e
		}
		sample := sha256.Sum256(buffer)
		data = binary.BigEndian.AppendUint64(data, uint64(offset))
		data = append(data, sample[:]...)
	}
	if !o.unchanged() {
		return nil, errSource
	}
	o.metadata = data
	return o, nil
}
func (o *original) etag() string { return `"` + hex.EncodeToString(o.digest[:]) + `"` }
func (o *original) ReadAt(buf []byte, off int64) (int, error) {
	if !o.unchanged() {
		return 0, errSource
	}
	n, e := o.file.ReadAt(buf, off)
	if !o.unchanged() {
		return 0, errSource
	}
	return n, e
}
