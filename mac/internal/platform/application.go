package platform

import "C"

import (
	"context"
	"encoding/json"
	"unsafe"

	"flowtv/mac/internal/remote"
)

const LocalMount = C.MNT_LOCAL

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
	value := C.pairCode()
	if value == nil {
		return nil, context.Canceled
	}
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
