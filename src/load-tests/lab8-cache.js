import http from 'k6/http';
import { Rate } from 'k6/metrics';
import { BASE_URL, createLoadUsers, deleteLoadUsers, json, passwordToken } from './lib/baseline.js';

const MODE = __ENV.MODE || 'stampede';
const VUS = Number(__ENV.VUS || 500);
const ITERATIONS = Number(__ENV.ITERATIONS || 500);
const KEY_COUNT = Number(__ENV.KEY_COUNT || 100);
const RATE = Number(__ENV.RATE || 150);
const DURATION = __ENV.DURATION || '40s';
const BOGUS = Number(__ENV.BOGUS || 200);
const PREFIX = `lt-cache-${__ENV.RUN_SUFFIX || Date.now()}`;
const PATH = '/api/v1/admin/lab/cache';

const failures = new Rate('lab_failures');

function buildScenarios() {
  if (MODE === 'stampede') {
    return { burst: { executor: 'shared-iterations', vus: VUS, iterations: ITERATIONS, maxDuration: '90s', exec: 'hotKey' } };
  }
  if (MODE === 'avalanche') {
    return {
      spread: {
        executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DURATION,
        preAllocatedVUs: 100, maxVUs: 500, exec: 'manyKeys',
      },
    };
  }
  if (MODE === 'penetration') {
    return { flood: { executor: 'constant-vus', vus: VUS, duration: DURATION, exec: 'bogusKeys' } };
  }
  throw new Error(`Unknown MODE ${MODE}`);
}

export const options = {
  scenarios: buildScenarios(),
  thresholds: {
    'http_req_duration{name:GET profile}': ['max>=0'],
    'http_reqs{name:GET profile}': ['count>=0'],
    'lab_failures': ['rate>=0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  setupTimeout: '300s',
  teardownTimeout: '120s',
};

const BOGUS_IDS = Array.from({ length: BOGUS }, (_, i) => `00000000-0000-4000-a000-${String(i).padStart(12, '0')}`);

export function setup() {
  const admin = passwordToken('superadmin', 'superadmin');
  const users = MODE === 'avalanche' ? createLoadUsers(admin, PREFIX, KEY_COUNT, false) : [];
  let hot = null;
  if (MODE === 'stampede') {
    const colleagues = http.get(`${BASE_URL}/api/v1/admin/users?page=0&size=1`, json(admin));
    hot = colleagues.json('content.0.id');
  }
  const warm = Array.from({ length: 40 }, () => ['GET', `${BASE_URL}/api/v1/admin/users/stats`, null, json(admin)]);
  for (let round = 0; round < 6; round++) {
    http.batch(warm);
  }
  http.del(`${BASE_URL}${PATH}`, null, json(admin));
  if (MODE === 'avalanche') {
    http.batch(users.map((user) => ['GET', `${BASE_URL}${PATH}/profile/${user.id}`, null, json(admin)]));
  }
  return { admin, users, hot };
}

function lookup(data, id) {
  const response = http.get(`${BASE_URL}${PATH}/profile/${id}`, json(data.admin, { tags: { name: 'GET profile' } }));
  failures.add(!(response.status === 200 || response.status === 404));
}

export function hotKey(data) {
  lookup(data, data.hot);
}

export function manyKeys(data) {
  lookup(data, data.users[Math.floor(Math.random() * data.users.length)].id);
}

export function bogusKeys(data) {
  lookup(data, BOGUS_IDS[Math.floor(Math.random() * BOGUS_IDS.length)]);
}

export function teardown(data) {
  if (data.users.length) {
    console.log(`teardown: deleted ${deleteLoadUsers(data.admin, data.users)}/${data.users.length} load users`);
  }
}

export function handleSummary(data) {
  const duration = data.metrics['http_req_duration{name:GET profile}'].values;
  const requests = data.metrics['http_reqs{name:GET profile}'].values;
  const report = {
    run: __ENV.RUN_NAME || MODE,
    mode: MODE,
    label: __ENV.ENV_LABEL || '',
    requests: requests.count,
    rps: requests.rate,
    avgMs: duration.avg,
    p50Ms: duration.med,
    p95Ms: duration['p(95)'],
    p99Ms: duration['p(99)'],
    maxMs: duration.max,
    errorRate: data.metrics.lab_failures ? data.metrics.lab_failures.values.rate : 0,
    testDurationMs: data.state.testRunDurationMs,
  };
  const fmt = (n, d = 1) => Number(n).toFixed(d);
  const line = `lab8 ${report.run}: ${report.requests} req, ${fmt(report.rps)} rps, p50 ${fmt(report.p50Ms)} ms, `
    + `p95 ${fmt(report.p95Ms)} ms, p99 ${fmt(report.p99Ms)} ms, errors ${fmt(report.errorRate * 100, 2)}%`;
  const name = report.run.replace(/[^a-zA-Z0-9_-]/g, '_');
  return { stdout: `${line}\n`, [`/results/lab8/${name}.json`]: JSON.stringify(report, null, 2) };
}
