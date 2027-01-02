package offer

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
)

const sampleSize = 65536

type Window struct {
	Start, End int64
	Offsets    [6]int64
}
type fileID struct {
	device   int32
	inode    uint64
	length   int64
	modified syscall.Timespec
}
type original struct {
	file     *os.File
	identity fileID
	version  [32]byte
	mime     string
	token    [32]byte
	metadata []byte
}

var errSource = errors.New("source_invalid")
var mediaTypes = []string{"video/x-matroska", "video/mp4", "video/webm", "video/quicktime", "video/x-msvideo", "video/mp2t", "video/mpeg"}

var movieTypes = map[string]byte{".mkv": 1, ".mp4": 2, ".m4v": 2, ".webm": 3, ".mov": 4, ".avi": 5, ".ts": 6, ".m2ts": 6, ".mpg": 7, ".mpeg": 7}

func SupportsMovie(path string) bool {
	_, ok := movieTypes[strings.ToLower(filepath.Ext(path))]
	return ok
}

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
	return fileID{s.Dev, s.Ino, s.Size, s.Mtimespec}, nil
}

func (o *original) unchanged() bool {
	id, e := identify(o.file)
	return e == nil && id == o.identity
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
	if id != (fileID{st.Dev, st.Ino, st.Size, st.Mtimespec}) {
		return nil, errSource
	}
	offsets, e := w.offsets(id.length)
	if e != nil {
		return nil, e
	}
	kind, ok := movieTypes[strings.ToLower(filepath.Ext(file.Name()))]
	if !ok {
		return nil, errSource
	}
	o := &original{file: file, identity: id, mime: mediaTypes[kind-1]}
	rand.Read(o.token[:])
	data := make([]byte, 0, 3*8+1+len(o.token)+len(offsets)*(8+sha256.Size))
	for _, n := range []int64{id.length, w.Start, w.End} {
		data = binary.BigEndian.AppendUint64(data, uint64(n))
	}
	data = append(data, kind)
	data = append(data, o.token[:]...)
	buffer := make([]byte, sampleSize)
	for _, offset := range offsets {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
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
	o.version = sha256.Sum256(data)
	o.metadata = append(o.version[:], data...)
	return o, nil
}
func (o *original) etag() string { return `"` + hex.EncodeToString(o.version[:]) + `"` }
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
