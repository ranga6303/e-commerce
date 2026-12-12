import http from 'k6/http';
import { sleep } from 'k6';

export const options = {
  stages: [
    { duration: '10s', target: 100 },  // Fast ramp to 100 VUs
    { duration: '20s', target: 400 },  // Spike to 400 concurrent VUs (saturates Tomcat's 200-thread pool)
    { duration: '20s', target: 500 },  // Push to 500 VUs with zero sleep
    { duration: '10s', target: 0 },    // Cool down
  ],
};

export default function () {
  const base = __ENV.BASE_URL;
  // Batch parallel requests per VU to multiply concurrency
  http.batch([
    ['GET', `${base}/v3/api-docs`],
    ['GET', `${base}/api/v1/products`],
    ['GET', `${base}/actuator/health`],
  ]);
}
