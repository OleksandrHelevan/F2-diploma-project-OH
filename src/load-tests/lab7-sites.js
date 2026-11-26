import http from 'k6/http';
import { md5 } from 'k6/crypto';
import { BASE_URL, baselineSummary, buildOptions, expect, json, passwordToken } from './lib/baseline.js';

const MODE = __ENV.MODE || 'write';
const HOT_SHARE = Number(__ENV.HOT_SHARE || 0);
const TENANTS = Number(__ENV.TENANTS || 50);
const SITE_URL = __ENV.SITE_URL || 'http://site-service:8087';

export const options = buildOptions('run');

function nameUuid(text) {
  const hex = md5(text, 'hex');
  const bytes = hex.match(/../g).map((h) => parseInt(h, 16));
  bytes[6] = (bytes[6] & 0x0f) | 0x30;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const h = bytes.map((b) => b.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

const TENANT_IDS = Array.from({ length: TENANTS }, (_, i) => nameUuid(`tenant-${i}`));

function pickTenant() {
  if (Math.random() < HOT_SHARE || TENANTS === 1) {
    return TENANT_IDS[0];
  }
  return TENANT_IDS[1 + Math.floor(Math.random() * (TENANTS - 1))];
}

export function setup() {
  return { token: passwordToken('foreman', 'foreman') };
}

export function run(data) {
  const tenant = pickTenant();
  if (MODE === 'write') {
    const body = JSON.stringify({ name: `Bench ${__VU}-${__ITER}`, address: 'Benchmark street 1', foremanId: tenant });
    expect(http.post(`${SITE_URL}/api/v1/sites`, body, json(data.token, { tags: { name: 'POST /sites' } })), [201]);
  } else if (MODE === 'read-local') {
    expect(http.get(`${SITE_URL}/api/v1/sites?companyId=${tenant}&limit=20`,
      json(data.token, { tags: { name: 'GET /sites?companyId' } })), [200]);
  } else if (MODE === 'fanout') {
    expect(http.get(`${SITE_URL}/api/v1/sites/stats`, json(data.token, { tags: { name: 'GET /sites/stats' } })), [200]);
  } else if (MODE === 'fanout-list') {
    expect(http.get(`${SITE_URL}/api/v1/sites?limit=50`, json(data.token, { tags: { name: 'GET /sites' } })), [200]);
  } else {
    throw new Error(`Unknown MODE ${MODE}`);
  }
}

export function handleSummary(data) {
  return baselineSummary(`lab7-${MODE}`, `site-service, mode=${MODE}, hot share=${HOT_SHARE}`, data);
}
