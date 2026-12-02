// k6 load test: publish 1,000 events/s for 60 seconds while Relay delivers them.
// Run: k6 run load-test/publish.js  (expects Relay on :8080 and load-test/receiver.py on :9000)
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.RELAY_URL || 'http://127.0.0.1:8080';
const RECEIVER = __ENV.RECEIVER_URL || 'http://127.0.0.1:9000/hook';

export const options = {
  scenarios: {
    publish: {
      executor: 'constant-arrival-rate',
      rate: 1000,
      timeUnit: '1s',
      duration: '60s',
      preAllocatedVUs: 100,
      maxVUs: 400,
    },
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    checks: ['rate>0.99'],
  },
};

export function setup() {
  const res = http.post(`${BASE}/api/v1/endpoints`,
    JSON.stringify({ url: RECEIVER, eventTypes: ['*'] }),
    { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'endpoint created': (r) => r.status === 201 });
}

export default function () {
  const body = JSON.stringify({
    type: 'order.created',
    payload: { orderId: `${__VU}-${__ITER}`, amount: 1499, currency: 'INR' },
  });
  const res = http.post(`${BASE}/api/v1/events`, body, {
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `vu${__VU}-it${__ITER}` },
  });
  check(res, { 'accepted': (r) => r.status === 202 });
}

export function handleSummary(data) {
  return { 'load-test/summary.json': JSON.stringify(data, null, 2) };
}
