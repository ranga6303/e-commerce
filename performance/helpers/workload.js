import { sleep } from 'k6';

export function pause() {
  const seconds = Number(__ENV.K6_SLEEP_SECONDS || '0.2');
  if (seconds > 0) sleep(seconds);
}

export function productId() {
  return __ENV.PRODUCT_ID || '00000000-0000-0000-0000-000000000001';
}
