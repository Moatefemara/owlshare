package owl

import (
	"context"
	"errors"
	"net"
	"strconv"
	"syscall"

	"golang.org/x/sys/unix"
)

func hide(string) {}

func full(err error) bool { return errors.Is(err, syscall.ENOSPC) || errors.Is(err, syscall.EDQUOT) }

func isClosed(err error) bool { return errors.Is(err, net.ErrClosed) }

func listenUDP(port int) (*net.UDPConn, error) {
	c := net.ListenConfig{Control: func(_, _ string, r syscall.RawConn) error {
		return r.Control(func(fd uintptr) {
			unix.SetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_REUSEADDR, 1)
			unix.SetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_BROADCAST, 1)
		})
	}}
	p, err := c.ListenPacket(context.Background(), "udp4", "0.0.0.0:"+strconv.Itoa(port))
	if err != nil {
		return nil, err
	}
	return p.(*net.UDPConn), nil
}

// FreeSpace is what is left on the disk that holds dir.
func FreeSpace(dir string) int64 {
	var s unix.Statfs_t
	if unix.Statfs(dir, &s) != nil {
		return 1 << 60
	}
	return int64(s.Bavail) * s.Bsize
}

// FileLimit is the largest file that the disk that holds dir can take.
func FileLimit(dir string) int64 {
	var s unix.Statfs_t
	if unix.Statfs(dir, &s) == nil && s.Type == 0x4d44 {
		return 1<<32 - 1
	}
	return 1<<63 - 1
}
