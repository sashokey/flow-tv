package platform

import "C"

import (
	"context"
	"encoding/json"
	"time"
	"unsafe"

	"flowtv/mac/internal/remote"
)

const LocalMount = C.MNT_LOCAL

type progressReport func(Key, int64)

type progressKey struct{}

func withProgress(ctx context.Context, report progressReport) context.Context {
	return context.WithValue(ctx, progressKey{}, report)
}

func Progress(ctx context.Context, stage Key, sent int64) {
	if report, ok := ctx.Value(progressKey{}).(progressReport); ok && ctx.Err() == nil {
		report(stage, sent)
	}
}

func BeginLaunch(ctx context.Context, cancel context.CancelFunc, name string) (context.Context, func()) {
	filename := C.CString(name)
	handle := C.beginLaunchProgress(filename)
	C.free(unsafe.Pointer(filename))
	done := make(chan struct{})
	go func() {
		tick := time.NewTicker(100 * time.Millisecond)
		defer tick.Stop()
		defer C.endLaunchProgress(handle)
		for {
			select {
			case <-done:
				return
			case <-tick.C:
				if C.launchCancelled(handle) != 0 {
					cancel()
					<-done
					return
				}
			}
		}
	}()
	report := func(key Key, sent int64) {
		stage := C.CString(string(key))
		defer C.free(unsafe.Pointer(stage))
		C.setLaunchProgress(handle, stage, C.longlong(sent))
	}
	return withProgress(ctx, report), func() { close(done) }
}

func KeepAwake() func() {
	token := C.beginActivity()
	return func() { C.endActivity(token) }
}
func Run(work func()) {
	C.prepareApplication()
	go work()
	C.runApplication()
}
func FinishSelection() { C.finishSelection() }
func Next() string     { return takeString(C.nextSelection()) }

func Select(items []remote.TV) (remote.TV, error) {
	names := make([]string, len(items))
	for i, item := range items {
		names[i] = item.Name
	}
	data, e := json.Marshal(names)
	if e != nil {
		return remote.TV{}, e
	}
	arg := C.CString(string(data))
	defer C.free(unsafe.Pointer(arg))
	selected := int(C.selectTV(arg))
	if selected < 0 || selected >= len(items) {
		return remote.TV{}, context.Canceled
	}
	return items[selected], nil
}
func Prompt(ctx context.Context) ([]byte, error) {
	if e := ctx.Err(); e != nil {
		return nil, e
	}
	Progress(ctx, "", 0)
	value := C.pairCode()
	if value == nil {
		return nil, context.Canceled
	}
	Progress(ctx, "connecting_tv", 0)
	defer C.free(unsafe.Pointer(value))
	length := int(C.strlen(value))
	b := unsafe.Slice((*byte)(unsafe.Pointer(value)), length)
	defer clear(b)
	return append([]byte(nil), b...), nil
}
func Notice(key Key, name string, action Key) bool {
	k, n, a := C.CString(string(key)), C.CString(name), C.CString(string(action))
	defer C.free(unsafe.Pointer(k))
	defer C.free(unsafe.Pointer(n))
	defer C.free(unsafe.Pointer(a))
	return C.notice(k, n, a) != 0
}
