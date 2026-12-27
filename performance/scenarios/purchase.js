import http from 'k6/http';
import crypto from 'k6/crypto';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { authHeader } from '../helpers/auth.js';

const mode = __ENV.MODE;
const n = Number(__ENV.COUNT);
const vus = Number(__ENV.VUS);
const soak = mode === 'soak';
const base = 'http://app:8080/api/v1/';
const json = {'Content-Type': 'application/json'};
const metrics = {};
for (const name of ['login_ok', 'attempted', 'completed', 'business', 'limited', 'faults', 'unexpected'])
    metrics[name] = new Counter(name);
for (const name of ['login_ms', 'checkout_ms', 'webhook_ms', 'purchase_ms', 'cart_delay_ms'])
    metrics[name] = new Trend(name, true);

export const options = {
    scenarios: { purchases: soak ?
        {executor: 'constant-vus', vus, duration: __ENV.SECONDS_LIMIT + 's', gracefulStop: '45s'} :
        {executor: 'shared-iterations', vus, iterations: n, maxDuration: __ENV.SECONDS_LIMIT + 's', gracefulStop: '30s'} },
    summaryTrendStats: ['p(50)', 'p(95)', 'p(99)'],
    thresholds: {unexpected: ['count==0']},
    maxRedirects: 0,
};

function reject(step, status) {
    if (status === 429 && __ENV.LIMITS === 'production') metrics.limited.add(1);
    else {
        metrics.unexpected.add(1);
        if (exec.scenario.iterationInTest < 20) console.error('unexpected ' + step + ' HTTP ' + status);
    }
    return false;
}

function batch(request, count) {
    return http.batch(Array.from({length: count}, () => request));
}

export default function () {
    const iteration = exec.scenario.iterationInTest;
    const started = Date.now();
    metrics.unexpected.add(0);
    try {
        if (iteration >= n) return reject('fixture', 0);
        const login = http.post(base + 'auth/login', JSON.stringify({
            email: 'buyer' + iteration + '@example.test', password: __ENV.PERF_PASSWORD
        }), {headers: json, timeout: '15s'});
        metrics.login_ms.add(login.timings.duration);
        if (login.status !== 200) return reject('login', login.status);
        metrics.login_ok.add(1);
        const headers = {...json, ...authHeader(login.json('token'))};
        const productId = '00000000-0000-4000-8000-' + String(iteration % Number(__ENV.PRODUCTS)).padStart(12, '0');
        const product = http.get(base + 'products/' + productId, {timeout: '10s'});
        if (product.status !== 200 || product.json('priceInPaise') !== 1000) return reject('product', product.status);
        const cart = () => http.get(base + 'cart', {headers, timeout: '10s'});
        const add = http.post(base + 'cart/items', JSON.stringify({productId, quantity: 1}), {headers, timeout: '15s'});
        if (add.status !== 200 || add.json('totalInPaise') !== 1000) return reject('cart', add.status);
        if (mode === 'mixed') {
            for (const response of [http.get(base + 'products'), cart(), http.get(base + 'orders', {headers})])
                if (response.status !== 200) return reject('mixed', response.status);
        }

        const key = '10000000-0000-4000-8000-' + String(iteration).padStart(12, '0');
        const count = mode === 'idempotency' ? 2 : 1;
        metrics.attempted.add(count);
        const orders = batch(['POST', base + 'checkout', JSON.stringify({shippingAddress: 'Fixture street'}),
            {headers: {...headers, 'Idempotency-Key': key}, timeout: '25s'}], count);
        let order;
        for (const response of orders) {
            metrics.checkout_ms.add(response.timings.duration);
            if (mode === 'inventory' && response.status === 409 && response.json('code') === 'INSUFFICIENT_STOCK') {
                metrics.business.add(1);
                return;
            }
            if (['reject','timeout'].includes(mode) && response.status === 502) {
                metrics.faults.add(1);
                return;
            }
            if (response.status !== 201) return reject('checkout', response.status);
            const candidate = response.json();
            if (order && order.orderId !== candidate.orderId) return reject('key divergence', 201);
            if (!order || candidate.razorpayOrderId) order = candidate;
        }
        if (!order.razorpayOrderId || order.amountInPaise !== 1000 || order.currency !== 'INR')
            return reject('checkout contract', 201);
        const body = JSON.stringify({entity:'event', event:'payment.captured', payload:{payment:{entity:{
            id:'pay_' + iteration, order_id:order.razorpayOrderId, amount:1000, currency:'INR', status:'captured'
        }}}});
        function hook(raw, suffix, invalid) {
            const signature = crypto.hmac('sha256', __ENV.PERF_WEBHOOK_SECRET, raw, 'hex');
            return ['POST', base + 'webhooks/razorpay', raw, {timeout:'20s', headers:{...json,
                'X-Razorpay-Signature': invalid ? '0'.repeat(64) : signature,
                'x-razorpay-event-id':'evt_' + iteration + suffix}}];
        }
        if (mode === 'delayed') sleep(Number(__ENV.DELAY));
        if (mode === 'invalid' || mode === 'amount') {
            const bad = mode === 'invalid';
            const res = http.batch([hook(bad ? body : body.replace('"amount":1000','"amount":999'), '_bad', bad)])[0];
            if (res.status !== (bad ? 401 : 400)) return reject('fault', res.status);
            metrics.faults.add(1);
        }
        const request = hook(body, '', false);
        const replies = mode === 'concurrent' ? http.batch([request, hook(body,'_again',false)]) :
            batch(request, mode === 'storm' ? 12 : mode === 'duplicate' ? 2 : 1);
        const accepted = Date.now();
        for (const res of replies) {
            metrics.webhook_ms.add(res.timings.duration);
            if (res.status !== 200) return reject('webhook', res.status);
        }
        if (mode === 'restart') return; // Host verifies completion after the crash.
        do {
            const state = cart();
            if (state.status !== 200) return reject('poll', state.status);
            if (state.json('items').length === 0) {
                metrics.cart_delay_ms.add(Date.now() - accepted);
                metrics.purchase_ms.add(Date.now() - started);
                metrics.completed.add(1);
                return;
            }
            sleep(0.1);
        } while (Date.now() - accepted < 20000);
        reject('cart deadline', 0);
    } catch (_) {
        reject('client exception', 0);
    } finally {
        if (soak) sleep(Math.max(0, 1 - (Date.now() - started) / 1000));
    }
}

export function handleSummary(data) {
    const result = {seconds:data.state.testRunDurationMs / 1000};
    for (const name of Object.keys(metrics)) result[name] = data.metrics[name]?.values || {};
    return {stdout: JSON.stringify(result) + '\n'};
}
