package remote

import (
	"context"
	"net/netip"
	"net/url"
)

const appLinks = 1 << 9
const ping = 1
const powerStatus = 1 << 5

type Control struct {
	Receiver [32]byte
	*channel
	ID     [32]byte
	Remote netip.AddrPort
	Local  netip.Addr
}

func (c *Control) pong(body []byte) error {
	request, err := decode(body)
	if err != nil {
		return err
	}
	return c.write(nested(9, number(1, request.numbers[1])))
}
func (c *Control) negotiate() error {
	var features uint64
	active := false
	for i := 0; i < 32; i++ {
		m, e := c.read()
		if e != nil {
			return e
		}
		if len(m.bodies) != 1 {
			return errProtocol
		}
		switch {
		case m.bodies[1] != nil:
			cfg, err := decode(m.bodies[1])
			if err != nil || cfg.numbers[1]&appLinks == 0 {
				return errProtocol
			}
			features = cfg.numbers[1] & (appLinks | ping | powerStatus)
			info := nested(2, number(3, 1), nested(4, []byte("1")), nested(5, []byte("atvremote")), nested(6, []byte("1.0.0")))
			e = c.write(nested(1, number(1, features), info))
		case m.bodies[2] != nil && features != 0:
			e = c.write(nested(2, number(1, features)))
			active = true
		case m.bodies[8] != nil:
			e = c.pong(m.bodies[8])
			if e == nil && active {
				return nil
			}
		case m.bodies[40] != nil && active:
			return nil
		case m.bodies[3] != nil:
			return errProtocol
		}
		if e != nil {
			return e
		}
	}
	return errProtocol
}
func (c *Control) keepAlive() {
	defer c.Close()
	for {
		m, e := c.read()
		if e != nil || m.bodies[3] != nil {
			return
		}
		if b, ok := m.bodies[8]; ok && c.pong(b) != nil {
			return
		}
	}
}
func (c *Control) Send(link *url.URL) error {
	if link == nil || link.Scheme != "flowtv" || link.Host != "play" || link.Path != "/v1" || link.User != nil || len(link.String()) > 2048 {
		return errProtocol
	}
	return c.write(nested(90, nested(1, []byte(link.String()))))
}
func (c *Controller) Launch(ctx context.Context, peer Peer, link *url.URL) error {
	control, err := c.Connect(ctx, peer)
	if err != nil {
		return err
	}
	defer control.Close()
	return control.Send(link)
}
