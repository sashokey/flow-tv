package remote

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"time"
)

var errProtocol = errors.New("remote_protocol")

const packetLimit = 65536

type message struct {
	numbers map[uint64]uint64
	bodies  map[uint64][]byte
}

func number(id, value uint64) []byte {
	return binary.AppendUvarint(binary.AppendUvarint(nil, id<<3), value)
}
func nested(id uint64, fields ...[]byte) []byte {
	body := bytes.Join(fields, nil)
	tag := binary.AppendUvarint(nil, id<<3|2)
	return append(binary.AppendUvarint(tag, uint64(len(body))), body...)
}
func decode(raw []byte) (message, error) {
	m := message{make(map[uint64]uint64), make(map[uint64][]byte)}
	r := bytes.NewReader(raw)
	for r.Len() > 0 {
		tag, e := binary.ReadUvarint(r)
		id := tag >> 3
		_, numeric := m.numbers[id]
		_, body := m.bodies[id]
		if e != nil || id == 0 || id >= 1<<29 || numeric || body {
			return message{}, errProtocol
		}
		value, e := binary.ReadUvarint(r)
		if e != nil {
			return message{}, errProtocol
		}
		switch tag & 7 {
		case 0:
			m.numbers[id] = value
		case 2:
			if value > uint64(r.Len()) {
				return message{}, errProtocol
			}
			m.bodies[id] = rBytes(raw, r, int(value))
		default:
			return message{}, errProtocol
		}
	}
	return m, nil
}
func rBytes(data []byte, r *bytes.Reader, n int) []byte {
	start := len(data) - r.Len()
	r.Seek(int64(n), io.SeekCurrent)
	return data[start : start+n]
}

type channel struct {
	net.Conn
	reader *bufio.Reader
}

func (c *channel) read() (message, error) {
	if err := c.SetReadDeadline(time.Now().Add(15 * time.Second)); err != nil {
		return message{}, err
	}
	size, err := binary.ReadUvarint(c.reader)
	if err != nil || size == 0 || size > packetLimit {
		return message{}, errProtocol
	}
	data := make([]byte, size)
	if _, err = io.ReadFull(c.reader, data); err != nil {
		return message{}, err
	}
	return decode(data)
}

func (c *channel) write(fields ...[]byte) error {
	body := bytes.Join(fields, nil)
	if len(body) > packetLimit {
		return errProtocol
	}
	frame := append(binary.AppendUvarint(nil, uint64(len(body))), body...)
	if err := c.SetWriteDeadline(time.Now().Add(5 * time.Second)); err != nil {
		return err
	}
	n, err := c.Write(frame)
	if err == nil && n != len(frame) {
		return io.ErrShortWrite
	}
	return err
}
