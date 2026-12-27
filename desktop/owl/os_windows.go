package owl

import (
	"context"
	"errors"
	"net"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"

	"golang.org/x/sys/windows"
)

func hide(p string) {
	if u, err := windows.UTF16PtrFromString(p); err == nil {
		windows.SetFileAttributes(u, windows.FILE_ATTRIBUTE_HIDDEN|windows.FILE_ATTRIBUTE_DIRECTORY)
	}
}

func full(err error) bool {
	return errors.Is(err, windows.ERROR_DISK_FULL) || errors.Is(err, windows.ERROR_HANDLE_DISK_FULL) || errors.Is(err, windows.ERROR_NOT_ENOUGH_QUOTA)
}

func isClosed(err error) bool { return errors.Is(err, net.ErrClosed) }

func listenUDP(port int) (*net.UDPConn, error) {
	c := net.ListenConfig{Control: func(_, _ string, r syscall.RawConn) error {
		return r.Control(func(fd uintptr) {
			windows.SetsockoptInt(windows.Handle(fd), windows.SOL_SOCKET, windows.SO_REUSEADDR, 1)
			windows.SetsockoptInt(windows.Handle(fd), windows.SOL_SOCKET, windows.SO_BROADCAST, 1)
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
	var free uint64
	u, err := windows.UTF16PtrFromString(dir)
	if err != nil || windows.GetDiskFreeSpaceEx(u, &free, nil, nil) != nil {
		return 1 << 60
	}
	return int64(min(free, 1<<62))
}

// FileLimit is the largest file that the disk that holds dir can take.
func FileLimit(dir string) int64 {
	b := make([]uint16, 260)
	fs := make([]uint16, 64)
	u, err := windows.UTF16PtrFromString(dir)
	if err == nil && windows.GetVolumePathName(u, &b[0], uint32(len(b))) == nil &&
		windows.GetVolumeInformation(&b[0], nil, 0, nil, nil, nil, &fs[0], uint32(len(fs))) == nil {
		if t := strings.ToUpper(windows.UTF16ToString(fs)); t == "FAT32" || t == "FAT" {
			return 1<<32 - 1
		}
	}
	return 1<<63 - 1
}

var _ = filepath.Base
