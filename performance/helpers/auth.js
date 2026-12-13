import http from 'k6/http';
import { check } from 'k6';
import { recordStatus } from './outcomes.js';

const password = __ENV.PERF_PASSWORD || 'PerformanceOnlyPassword-123!';

export function registerCustomer(baseUrl, suffix) {
  const email = `perf-${suffix}-${__VU}-${Date.now()}@example.test`;
  const response = http.post(`${baseUrl}/api/v1/auth/register`, JSON.stringify({ name: `Performance ${suffix}`, email, password, defaultAddress: 'Performance Test Address' }), { headers: { 'Content-Type': 'application/json' } });
  recordStatus(response, [200, 201, 409]);
  check(response, { 'registration is accepted': (r) => [200, 201, 409].includes(r.status) });
  return { email, password };
}

export function login(baseUrl, credentials) {
  const response = http.post(`${baseUrl}/api/v1/auth/login`, JSON.stringify(credentials), { headers: { 'Content-Type': 'application/json' }, tags: { workload: 'authentication' } });
  recordStatus(response, [200]);
  check(response, { 'login succeeds': (r) => r.status === 200 });
  return response.status === 200 ? response.json('token') : null;
}

export function authHeader(token) {
  return token ? { Authorization: `Bearer ${token}` } : {};
}

export { password };
