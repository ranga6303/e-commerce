import http from 'k6/http';
import { check } from 'k6';
import { optionsFor } from '../profiles.js';
import { registerCustomer, login, authHeader } from '../helpers/auth.js';
import { pause, productId } from '../helpers/workload.js';
import { recordStatus } from '../helpers/outcomes.js';

export const options = optionsFor();
const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:18080';
let vuCredentials;

export default function () {
  vuCredentials ??= registerCustomer(baseUrl, `cart-${__VU}`);
  const credentials = vuCredentials;
  const token = login(baseUrl, credentials);
  const headers = { ...authHeader(token), 'Content-Type': 'application/json' };
  const cart = http.get(`${baseUrl}/api/v1/cart`, { headers, tags: { workload: 'cart-read' } });
  recordStatus(cart, [200]);
  check(cart, { 'cart read is successful': (r) => r.status === 200 });
  const add = http.post(`${baseUrl}/api/v1/cart/items`, JSON.stringify({ productId: productId(), quantity: 1 }), { headers, tags: { workload: 'cart-add' } });
  recordStatus(add, [200, 201]);
  check(add, { 'cart add is accepted': (r) => [200, 201].includes(r.status) });
  const update = http.put(`${baseUrl}/api/v1/cart/items/${productId()}`, JSON.stringify({ quantity: 2 }), { headers, tags: { workload: 'cart-update' } });
  recordStatus(update, [200]);
  check(update, { 'cart update is accepted': (r) => r.status === 200 });
  const remove = http.del(`${baseUrl}/api/v1/cart/items/${productId()}`, null, { headers, tags: { workload: 'cart-remove' } });
  recordStatus(remove, [200, 204]);
  check(remove, { 'cart remove is accepted': (r) => [200, 204].includes(r.status) });
  pause();
}
