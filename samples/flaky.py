"""Sample workload: runs for ~2 seconds, then crashes with exit code 3.
Used to demonstrate crash detection (Phase 1) and restart strategies (Phase 3)."""
import sys
import time

print("flaky.py: starting up", flush=True)
for i in range(4):
    print(f"flaky.py: working... tick {i}", flush=True)
    time.sleep(0.5)
print("flaky.py: simulated fatal error!", file=sys.stderr, flush=True)
sys.exit(3)
