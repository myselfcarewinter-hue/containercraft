"""Sample workload for the TCP health check (Phase 3).

Usage: python samples/hang_server.py <port> <seconds>

Accepts TCP connections on 127.0.0.1:<port> for <seconds>, then closes the port but keeps
running: the process is alive but "hung". Only a TCP health check can notice this.
"""
import socket
import sys
import threading
import time

port = int(sys.argv[1])
serve_for = float(sys.argv[2])

server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
server.bind(("127.0.0.1", port))
server.listen(50)


def accept_loop():
    while True:
        try:
            conn, _ = server.accept()
            conn.close()
        except OSError:
            return  # socket closed


threading.Thread(target=accept_loop, daemon=True).start()
print(f"hang_server.py: serving on 127.0.0.1:{port} for {serve_for}s", flush=True)
time.sleep(serve_for)
server.close()
print("hang_server.py: stopped accepting connections (simulated hang), still alive", flush=True)
while True:
    time.sleep(1)
