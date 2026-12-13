import http from 'k6/http';
import { check } from 'k6';
import { optionsFor } from '../profiles.js';
import { registerCustomer, login, password } from '../helpers/auth.js';
import { pause } from '../helpers/workload.js';
import { recordStatus } from '../helpers/outcomes.js';

export const options = optionsFor();
const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:18080';

export function setup() {
  return registerCustomer(baseUrl, 'auth');
}

export default function (credentials) {
  const token = login(baseUrl, credentials);
  check({ token }, { 'JWT is returned': (value) => Boolean(value.token) });
  const invalid = http.post(`${baseUrl}/api/v1/auth/login`, JSON.stringify({ email: credentials.email, password: `${password}-invalid` }), { headers: { 'Content-Type': 'application/json' }, tags: { workload: 'auth-failure' } });
  recordStatus(invalid, [401, 403, 429]);
  check(invalid, { 'invalid login is rejected': (r) => [401, 403, 429].includes(r.status) });
  pause();
}
