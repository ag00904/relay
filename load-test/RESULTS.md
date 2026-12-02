# Load test results

Measured automatically by GitHub Actions on every push to `main` (see `.github/workflows/ci.yml`).

| | |
|---|---|
| Run date (UTC) | 2026-12-02 15:41 |
| Machine | GitHub-hosted runner, 4 vCPU, Linux |
| Setup | Relay (1 instance) + PostgreSQL 16 + local receiver; k6 with 50 concurrent clients for 60s |
| Events published | 208,365 |
| Publish throughput | 3,468 events/s |
| Publish API latency | median 11.5 ms, p95 27.5 ms, p99 59.8 ms |
| Successful publishes | 100.00% |
| Webhooks delivered | 12,759 |
| Queue drained after load ended in | 600.2s |
| End-to-end delivery throughput | 19 webhooks/s |
| Final queue state | {"PENDING": 161048, "IN_FLIGHT": 92, "RETRY": 34466, "DELIVERED": 12759, "DEAD": 0} |
