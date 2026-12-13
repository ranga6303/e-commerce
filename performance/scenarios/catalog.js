import http from 'k6/http';
import { check } from 'k6';
import { optionsFor } from '../profiles.js';
import { pause, productId } from '../helpers/workload.js';
import { recordStatus } from '../helpers/outcomes.js';

export const options = optionsFor();
const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:18080';

export default function () {
  const listing = http.get(`${baseUrl}/api/v1/products?limit=20`, { tags: { workload: 'catalog-list' } });
  recordStatus(listing, [200]);
  check(listing, { 'catalog listing is successful': (r) => r.status === 200 });
  const detail = http.get(`${baseUrl}/api/v1/products/${productId()}`, { tags: { workload: 'catalog-detail' } });
  recordStatus(detail, [200]);
  check(detail, { 'catalog detail is successful': (r) => r.status === 200 });
  const cursor = listing.status === 200 ? listing.json('nextCursor') : null;
  if (cursor) {
    const next = http.get(`${baseUrl}/api/v1/products?limit=20&cursor=${encodeURIComponent(cursor)}`, { tags: { workload: 'catalog-keyset' } });
    recordStatus(next, [200]);
    check(next, { 'keyset page is successful': (r) => r.status === 200 });
  }
  pause();
}
