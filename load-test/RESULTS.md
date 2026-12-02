# Load test results

Measured automatically by GitHub Actions on every push to `main` (see `.github/workflows/ci.yml`).

| | |
|---|---|
| Run date (UTC) | 2026-12-02 15:44 |
| Machine | GitHub-hosted runner, 4 vCPU, Linux |
| Setup | Relay (1 instance) + PostgreSQL 16 + local receiver; k6 publishing at a constant 1,000 events/s for 60s |
| Events published | 59,523 |
| Publish throughput | 991 events/s |
| Publish API latency | median 2.2 ms, p95 86.0 ms, p99 408.8 ms |
| Successful publishes | 100.00% |
| Webhooks delivered | 59,523 |
| Queue drained after load ended in | 0.0s |
| End-to-end delivery throughput | 990 webhooks/s |
| Final queue state | {"PENDING": 0, "IN_FLIGHT": 0, "RETRY": 0, "DELIVERED": 59523, "DEAD": 0} |
