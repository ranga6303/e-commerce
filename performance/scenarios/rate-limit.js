import http from 'k6/http';
import { check } from 'k6';
import { optionsFor } from '../profiles.js';
import { recordStatus } from '../helpers/outcomes.js';

export const options = optionsFor();
const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:18080';

export default function () {
  const response = http.get(`${baseUrl}/api/v1/products?limit=20`, { tags: { workload: 'rate-limit' } });
  recordStatus(response, [200, 429]);
  check(response, { 'rate limit outcome is explicit': (r) => [200, 429].includes(r.status), 'rate limit includes retry guidance when exceeded': (r) => r.status !== 429 || Boolean(r.headers['Retry-After']) });
}
