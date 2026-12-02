"""Waits for Relay to drain its queue after the k6 run, then writes load-test/RESULTS.md."""
import datetime
import json
import os
import platform
import time
import urllib.request

RELAY = os.environ.get("RELAY_URL", "http://127.0.0.1:8080")
RECEIVER = os.environ.get("RECEIVER_COUNT_URL", "http://127.0.0.1:9000/count")


def get(url):
    with urllib.request.urlopen(url, timeout=10) as r:
        return r.read().decode()


summary = json.load(open("load-test/summary.json"))
m = summary["metrics"]
published = int(m["http_reqs"]["values"]["count"]) - 1  # minus the setup request
duration_s = summary["state"]["testRunDurationMs"] / 1000
lat = m["http_req_duration"]["values"]
checks = m["checks"]["values"]["rate"]

drain_start = time.time()
while True:
    stats = json.loads(get(f"{RELAY}/api/v1/stats"))
    outstanding = stats["PENDING"] + stats["IN_FLIGHT"] + stats["RETRY"]
    if outstanding == 0 or time.time() - drain_start > 300:
        break
    time.sleep(0.5)
drain_s = time.time() - drain_start

received = int(get(RECEIVER))
total_s = duration_s + drain_s
cpus = os.cpu_count()

report = f"""# Load test results

Measured automatically by GitHub Actions on every push to `main` (see `.github/workflows/ci.yml`).

| | |
|---|---|
| Run date (UTC) | {datetime.datetime.utcnow().strftime('%Y-%m-%d %H:%M')} |
| Machine | GitHub-hosted runner, {cpus} vCPU, {platform.system()} |
| Setup | Relay (1 instance) + PostgreSQL 16 + local receiver; k6 publishing at a constant 1,000 events/s for {duration_s:.0f}s |
| Events published | {published:,} |
| Publish throughput | {published / duration_s:,.0f} events/s |
| Publish API latency | median {lat['med']:.1f} ms, p95 {lat['p(95)']:.1f} ms, p99 {lat['p(99)']:.1f} ms |
| Successful publishes | {checks * 100:.2f}% |
| Webhooks delivered | {received:,} |
| Queue drained after load ended in | {drain_s:.1f}s |
| End-to-end delivery throughput | {received / total_s:,.0f} webhooks/s |
| Final queue state | {json.dumps(stats)} |
"""
open("load-test/RESULTS.md", "w").write(report)
print(report)
