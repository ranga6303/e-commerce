import http from 'k6/http';

export const options = {
  vus: 300,
  duration: '30s',
};

export default function () {
  const unique = `${__VU}_${__ITER}_${Date.now()}`;
  const payload = JSON.stringify({
    email: `load_${unique}@test.com`,
    password: __ENV.MYSQL_PASSWORD,
    fullName: `Load User ${unique}`,
  });

  http.post(`${__ENV.BASE_URL}/api/v1/auth/register`, payload, {
    headers: { 'Content-Type': 'application/json' },
  });
}
