export const profiles = {
  smoke: {
    stages: [{ duration: '10s', target: 2 }, { duration: '20s', target: 2 }, { duration: '10s', target: 0 }],
    thresholds: { unexpected_status: ['rate<0.05'], http_req_duration: ['p(95)<1000'] },
  },
  normal: {
    stages: [{ duration: '30s', target: 10 }, { duration: '60s', target: 25 }, { duration: '30s', target: 0 }],
    thresholds: { unexpected_status: ['rate<0.03'], http_req_duration: ['p(95)<750', 'p(99)<1500'] },
  },
  stress: {
    stages: [{ duration: '30s', target: 25 }, { duration: '60s', target: 75 }, { duration: '60s', target: 100 }, { duration: '30s', target: 0 }],
    thresholds: { unexpected_status: ['rate<0.10'], http_req_duration: ['p(95)<1500', 'p(99)<3000'] },
  },
  spike: {
    stages: [{ duration: '15s', target: 5 }, { duration: '5s', target: 100 }, { duration: '30s', target: 100 }, { duration: '15s', target: 0 }],
    thresholds: { unexpected_status: ['rate<0.15'], http_req_duration: ['p(95)<2000', 'p(99)<4000'] },
  },
  sustained: {
    stages: [{ duration: '60s', target: 25 }, { duration: '10m', target: 25 }, { duration: '60s', target: 0 }],
    thresholds: { unexpected_status: ['rate<0.05'], http_req_duration: ['p(95)<1000', 'p(99)<2000'] },
  },
};

export function optionsFor(profile = __ENV.K6_PROFILE || 'smoke') {
  const selected = profiles[profile] || profiles.smoke;
  return { stages: selected.stages, thresholds: selected.thresholds, summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'] };
}
