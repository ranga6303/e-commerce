#!/usr/bin/env bash
set -euo pipefail

output_dir="${1:?usage: capture-metrics.sh OUTPUT_DIR [INTERVAL_SECONDS] [DURATION_SECONDS]}"
interval="${2:-5}"
duration="${3:-60}"
project=ecommerce-performance
compose=(docker compose -p "$project" -f performance/docker-compose.yml)
mkdir -p "$output_dir"

case "$interval:$duration" in
  *[!0-9:]*|*:0|0:*) echo 'interval and duration must be positive integers' >&2; exit 2 ;;
esac

printf 'timestamp,service,cpu_percent,memory_usage,memory_limit,memory_percent,net_input,net_output,pids\n' > "$output_dir/docker-stats.csv"
printf 'timestamp,metric,measurements\n' > "$output_dir/actuator-metrics.csv"
printf 'timestamp,redis_section,data\n' > "$output_dir/redis-info.csv"
printf 'timestamp,query_digest,count,avg_latency_ps,rows_examined,rows_sent\n' > "$output_dir/mysql-query-digests.csv"
printf 'timestamp,lock_waits,metadata_locks,data_locks\n' > "$output_dir/mysql-locks.csv"

if ! "${compose[@]}" exec -T app sh -c 'command -v jcmd >/dev/null 2>&1'; then
  printf 'JFR unavailable: disposable runtime image does not contain jcmd/jstack; no JVM diagnostic was started.\n' > "$output_dir/jfr.txt"
fi

end=$((SECONDS + duration))
while (( SECONDS < end )); do
  timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  docker stats --no-stream --format "${timestamp},{{.Name}},{{.CPUPerc}},{{.MemUsage}},{{.MemPerc}},{{.NetIO}},{{.PIDs}}" \
    "$(${compose[@]} ps -q app)" "$(${compose[@]} ps -q mysql)" "$(${compose[@]} ps -q redis)" \
    >> "$output_dir/docker-stats.csv"

  for metric in jvm.memory.used jvm.gc.pause jvm.threads.live hikaricp.connections hikaricp.connections.active hikaricp.connections.idle hikaricp.connections.pending http.server.requests; do
    value=$(curl -fsS --max-time 3 "http://127.0.0.1:18080/actuator/metrics/$metric" 2>/dev/null || printf '{"error":"unavailable"}')
    printf '%s,%s,%s\n' "$timestamp" "$metric" "$(printf '%s' "$value" | tr '\n' ' ')" >> "$output_dir/actuator-metrics.csv"
  done

  redis_data=$("${compose[@]}" exec -T redis redis-cli INFO stats 2>/dev/null | tr '\n' ';' || printf 'unavailable')
  printf '%s,stats,%s\n' "$timestamp" "$redis_data" >> "$output_dir/redis-info.csv"

  "${compose[@]}" exec -T mysql mysql --protocol=tcp -uroot -pperformance_root_password ecommerce --batch --skip-column-names \
    -e "SELECT DIGEST_TEXT,COUNT_STAR,AVG_TIMER_WAIT,ROWS_EXAMINED,ROWS_SENT FROM performance_schema.events_statements_summary_by_digest ORDER BY SUM_TIMER_WAIT DESC LIMIT 10;" \
    2>/dev/null | awk -v ts="$timestamp" 'BEGIN{OFS=","} {gsub(/[\r\n]+/," ",$1); print ts,"\"" $1 "\"",$2,$3,$4,$5}' >> "$output_dir/mysql-query-digests.csv" || true
  "${compose[@]}" exec -T mysql mysql --protocol=tcp -uroot -pperformance_root_password ecommerce --batch --skip-column-names \
    -e "SELECT (SELECT COUNT(*) FROM performance_schema.events_waits_summary_global_by_event_name WHERE EVENT_NAME LIKE '%lock%' AND COUNT_STAR > 0), (SELECT COUNT(*) FROM performance_schema.metadata_locks), (SELECT COUNT(*) FROM performance_schema.data_locks);" \
    2>/dev/null | awk -v ts="$timestamp" 'BEGIN{OFS=","} {print ts,$1,$2,$3}' >> "$output_dir/mysql-locks.csv" || true

  sleep "$interval"
done
