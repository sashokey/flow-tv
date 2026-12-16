package platform

import "C"

import (
	"context"
	"encoding/json"
	"net"
	"net/netip"
	"unsafe"

	"flowtv/mac/internal/remote"
)

func takeString(value *C.char) string {
	if value == nil {
		return ""
	}
	defer C.free(unsafe.Pointer(value))
	return C.GoString(value)
}
func localizedString(key Key, arg string) string {
	k, v := C.CString(string(key)), C.CString(arg)
	defer C.free(unsafe.Pointer(k))
	defer C.free(unsafe.Pointer(v))
	return takeString(C.translateString(k, v))
}
func localizedCount(key Key, n int32) string {
	k := C.CString(string(key))
	defer C.free(unsafe.Pointer(k))
	return takeString(C.translateCount(k, C.int(n)))
}

type service struct {
	Name    string
	Address string
	Port    int
}

func candidates(rows []service, lan []netip.Prefix) []remote.TV {
	var devices []remote.TV
	seen := map[netip.AddrPort]bool{}
	for _, row := range rows {
		addr, e := netip.ParseAddr(row.Address)
		if e != nil || !addr.Is4() || !addr.IsPrivate() || row.Port < 1024 || row.Port >= 65535 || row.Name == "" {
			continue
		}
		target := netip.AddrPortFrom(addr, uint16(row.Port))
		if seen[target] {
			continue
		}
		for _, subnet := range lan {
			if subnet.Contains(addr) && subnet.Addr() != addr {
				devices = append(devices, remote.TV{Name: row.Name, Control: target, Pairing: netip.AddrPortFrom(addr, target.Port()+1)})
				seen[target] = true
				break
			}
		}
	}
	return devices
}

func Discover(ctx context.Context) ([]remote.TV, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	Progress(ctx, "finding_tv", 0)
	data := takeString(C.browseTelevisions())
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	var rows []service
	if json.Unmarshal([]byte(data), &rows) != nil {
		return nil, remote.ErrUnavailable
	}
	addresses, e := net.InterfaceAddrs()
	if e != nil {
		return nil, e
	}
	var networks []netip.Prefix
	for _, a := range addresses {
		if prefix, err := netip.ParsePrefix(a.String()); err == nil && prefix.Addr().Is4() && prefix.Addr().IsPrivate() {
			networks = append(networks, prefix)
		}
	}
	found := candidates(rows, networks)
	if len(found) == 0 {
		return nil, remote.ErrUnavailable
	}
	Progress(ctx, "connecting_tv", 0)
	return found, nil
}
