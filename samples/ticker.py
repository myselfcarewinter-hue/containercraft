"""Sample workload: a long-running 'service' that prints a heartbeat every second until stopped.
Used in the Phase 2 shell demo (deploy / status / stop / restore)."""
import os
import time

name = os.environ.get("TICKER_NAME", "ticker")
print(f"{name}: started, pid={os.getpid()}", flush=True)
n = 0
while True:
    n += 1
    print(f"{name}: tick {n}", flush=True)
    time.sleep(1)
