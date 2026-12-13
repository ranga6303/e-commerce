import { Rate } from 'k6/metrics';

export const unexpectedStatus = new Rate('unexpected_status');

export function recordStatus(response, allowedStatuses) {
  unexpectedStatus.add(!allowedStatuses.includes(response.status));
  return response;
}
