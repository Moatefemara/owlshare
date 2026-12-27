import socket, sys, threading, os, ctypes
# relay.py PORT NETNS THEIRS [HOST] : a door from this machine to a port seen from inside a namespace
port, ns, to = int(sys.argv[1]), sys.argv[2], int(sys.argv[3])
host = sys.argv[4] if len(sys.argv) > 4 else '127.0.0.1'
s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(('127.0.0.1', port)); s.listen(64)
ctypes.CDLL(None).setns(os.open('/run/netns/' + ns, os.O_RDONLY), 0x40000000)
def pump(a, b):
    try:
        while (d := a.recv(65536)): b.sendall(d)
    except OSError: pass
    for x in (a, b):
        try: x.shutdown(2)
        except OSError: pass
while True:
    c, _ = s.accept(); o = socket.create_connection((host, to))
    threading.Thread(target=pump, args=(c, o), daemon=True).start(); threading.Thread(target=pump, args=(o, c), daemon=True).start()
