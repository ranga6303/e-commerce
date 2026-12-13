import http from 'k6/http';
import crypto from 'k6/crypto';
import { check } from 'k6';
import { optionsFor } from '../profiles.js';
import { registerCustomer, login, authHeader } from '../helpers/auth.js';
import { pause, productId } from '../helpers/workload.js';
import { recordStatus } from '../helpers/outcomes.js';

export const options = optionsFor();
const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:18080';
let vuCredentials;

export default function () {
  vuCredentials ??= registerCustomer(baseUrl, `checkout-${__VU}`);
  const credentials = vuCredentials;
  const token = login(baseUrl, credentials);
  const headers = { ...authHeader(token), 'Content-Type': 'application/json' };
  const add = http.post(`${baseUrl}/api/v1/cart/items`, JSON.stringify({ productId: productId(), quantity: 1 }), { headers });
  recordStatus(add, [200, 201, 409, 429]);
  if (![200, 201].includes(add.status)) {
    check(add, { 'cart setup is accepted or rate limited': (r) => [200, 201, 409, 429].includes(r.status) });
    pause();
    return;
  }
  const idempotencyKey = `00000000-0000-0000-0000-${String(__VU).padStart(12, '0')}`;
  const payload = JSON.stringify({ shippingAddress: 'Performance Test Address' });
  const response = http.post(`${baseUrl}/api/v1/checkout`, payload, { headers: { ...headers, 'Idempotency-Key': idempotencyKey }, tags: { workload: 'checkout' } });
  recordStatus(response, [200, 201, 409, 429, 502, 504]);
  check(response, { 'checkout has an expected business outcome': (r) => [200, 201, 409, 429, 502, 504].includes(r.status), 'checkout has no unexpected server error': (r) => r.status < 500 || [502, 504].includes(r.status) });
  if ([200, 201].includes(response.status)) {
    const gatewayOrderId = response.json('razorpayOrderId');
    const body = JSON.stringify({ event: 'payment.captured', payload: { payment: { entity: {
      order_id: gatewayOrderId, id: `perf_payment_${__VU}_${__ITER}`, amount: 1000,
    } } } });
    const signature = crypto.hmac('sha256', __ENV.PERF_WEBHOOK_SECRET || 'performance_test_webhook', body, 'hex');
    const webhook = http.post(`${baseUrl}/api/v1/webhooks/razorpay`, body, {
      headers: { 'Content-Type': 'application/json', 'X-Razorpay-Signature': signature, 'x-razorpay-event-id': `perf_event_${__VU}_${__ITER}` },
      tags: { workload: 'payment-webhook' },
    });
    recordStatus(webhook, [200]);
    check(webhook, { 'payment webhook is accepted': (r) => r.status === 200 });
  }
  const repeated = http.post(`${baseUrl}/api/v1/checkout`, payload, { headers: { ...headers, 'Idempotency-Key': idempotencyKey }, tags: { workload: 'checkout-idempotency' } });
  recordStatus(repeated, [200, 201, 409, 429, 502, 504]);
  check(repeated, { 'repeated checkout remains bounded': (r) => [200, 201, 409, 429, 502, 504].includes(r.status) });
  pause();
}
