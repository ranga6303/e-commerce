"""Run packaged payment scenarios without host ports, .env or existing databases."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess as sp
import sys
import time
from contextlib import ExitStack

import bcrypt

ROOT = Path(__file__).resolve().parents[1]
JAVA = "eclipse-temurin:21-jdk"
TARGETS = dict(smoke=(10, 2), baseline=(1000, 8), stress=(10000, 32), spike=(500, 500),
               soak=(0, 2), inventory=(20, 8), idempotency=(6, 2), duplicate=(10, 4),
               concurrent=(10, 4), storm=(5, 2), mixed=(20, 4), delayed=(4, 2),
               invalid=(4, 2), amount=(4, 2), reject=(1, 1), timeout=(1, 1),
               redis=(1, 1), mysql=(1, 1), restart=(1, 1))


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def docker(*args, data=None, timeout=25, env=None, check=True):
    p = sp.run(["docker", *args], input=data, capture_output=True, text=True, timeout=timeout,
               env={**os.environ, **(env or {})})
    if check and p.returncode:
        raise RuntimeError(f"docker {args[0]} failed ({p.returncode})")
    return p.stdout.strip()


def wait_for(label, probe, seconds=90):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        if probe():
            return
        time.sleep(.5)
    raise RuntimeError(label + " deadline")


class Run:
    def __init__(self, args, cleanup):
        self.args = args
        self.mode = args.scenario
        self.cleanup = cleanup
        self.ids = {}
        self.net = "f2-" + secrets.token_hex(8)
        self.samples = []
        self.env = {k: secrets.token_hex(32) for k in (
            "MYSQL_PASSWORD MYSQL_ROOT_PASSWORD JWT_SECRET EMAIL_ENCRYPTION_KEY ACTUATOR_TOKEN "
            "OPERATOR_TOKEN RAZORPAY_KEY_ID RAZORPAY_KEY_SECRET RAZORPAY_WEBHOOK_SECRET PERF_PASSWORD"
        ).split()}

    def start(self, name, image, env, flags, *command):
        opts = [part for k in env for part in ("-e", k)]
        cid = docker("run", "--pull=never", "-d", "--network", self.net, "--network-alias", name,
                     "--label", "payment-run=" + self.net, "--log-driver", "none",
                     *flags, *opts, image, *command, env=env)
        require(re.fullmatch("[a-f0-9]{64}", cid), "invalid container ID")
        self.ids[name] = cid
        self.cleanup.callback(docker, "rm", "-f", "-v", cid)

    def execute(self, name, *cmd, **kw):
        return docker("exec", "-i", self.ids[name], *cmd, **kw)

    def mysql_cmd(self):
        return ["sh", "-c", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -B ecommerce']

    def sql(self, query, readonly=True, **kw):
        if readonly:
            query = "START TRANSACTION READ ONLY;\n" + query + ";\nROLLBACK;"
        return self.execute("mysql", *self.mysql_cmd(), data=query, **kw)

    def curl(self, url, **kw):
        return self.execute("driver", "curl", "-fsS", "--max-time", "4", url, check=False, **kw)

    def healthy(self):
        return '"UP"' in self.curl("http://app:8080/actuator/health")

    def setup(self):
        jar, = (ROOT.parent / "target").glob("*.jar")
        require(shutil.which("k6"), "install k6")
        network = docker("network", "create", "--internal", self.net)
        self.cleanup.callback(docker, "network", "rm", network)
        db = dict(MYSQL_DATABASE="ecommerce", MYSQL_USER="buyer", MYSQL_PASSWORD=self.env["MYSQL_PASSWORD"])
        self.start("mysql", "mysql:8.4", {**db, "MYSQL_ROOT_PASSWORD": self.env["MYSQL_ROOT_PASSWORD"]},
                   ["--tmpfs", "/var/lib/mysql:rw,size=1536m"], "--innodb-buffer-pool-size=192M")
        self.start("redis", "redis:7.4-alpine", {}, ["--tmpfs", "/data"])
        self.start("mock", "wiremock/wiremock:3.9.1", {"JAVA_TOOL_OPTIONS": "-Xmx320m"},
                   ["-v", f"{ROOT}/wiremock:/home/wiremock:ro"],
                   "--global-response-templating", "--max-request-journal-entries", str(self.args.count + 1000))
        self.start("driver", JAVA, dict(PERF_PASSWORD=self.env["PERF_PASSWORD"],
                   PERF_WEBHOOK_SECRET=self.env["RAZORPAY_WEBHOOK_SECRET"], MODE=self.mode,
                   COUNT=str(self.args.count), VUS=str(self.args.vus), SECONDS_LIMIT=str(self.args.seconds),
                   PRODUCTS=str(self.args.products), LIMITS=self.args.limits, DELAY=str(self.args.delay),
                   K6_NO_USAGE_REPORT="true", K6_NO_COLOR="true"),
                   ["-v", f"{ROOT}:/perf:ro", "-v", f"{shutil.which('k6')}:/bin/k6:ro"], "sleep", "infinity")
        wait_for("WireMock", lambda: self.curl("http://mock:8080/__admin/mappings"))
        if self.mode in ("reject", "timeout"):
            response = (dict(status=400, jsonBody={"error": {"code": "BAD_REQUEST_ERROR"}})
                        if self.mode == "reject" else dict(status=200, fixedDelayMilliseconds=13000,
                                                           jsonBody={"id": "order_delayed"}))
            stub = dict(priority=1, request=dict(method="POST", urlPath="/v1/orders"), response=response)
            require(self.execute("driver", "curl", "-fsS", "-H", "Content-Type: application/json",
                                 "-d", "@-", "http://mock:8080/__admin/mappings", data=json.dumps(stub)), "stub")
        wait_for("MySQL", lambda: self.sql("SELECT 1", check=False) == "1")
        app = {k: v for k, v in self.env.items() if k not in ("MYSQL_ROOT_PASSWORD", "PERF_PASSWORD")}
        if self.args.limits == "capacity":
            app.update({"RATE_LIMIT_" + k + "_REQUESTS_PER_MINUTE": "100000"
                        for k in ("PRODUCT", "AUTH", "CHECKOUT")})
        self.start("app", JAVA, dict(app, **db, SPRING_PROFILES_ACTIVE="prod",
                   MYSQL_HOST="mysql", REDIS_HOST="redis", EMAIL_PROVIDER="logging",
                   RAZORPAY_API_URL="http://mock:8080", OTEL_SDK_DISABLED="true"),
                   ["-v", f"{jar}:/service.jar:ro", "--user", "10001:10001"],
                   "java", "-Xmx768m", "-jar", "/service.jar")
        wait_for("application", self.healthy, 140)
        versions = self.sql("SELECT version FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL ORDER BY installed_rank")
        require(versions.split() == list(map(str, range(1, 11))), "Flyway versions")
        self.seed()
        print("ready Flyway V1-V10", flush=True)

    def seed(self):
        hashed = bcrypt.hashpw(self.env["PERF_PASSWORD"].encode(), bcrypt.gensalt(rounds=10, prefix=b"2a")).decode()
        for first in range(0, self.args.count, 1000):
            values = ",".join(f"(UUID_TO_BIN('20000000-0000-4000-8000-{i:012}'),'Buyer','buyer{i}@example.test','{hashed}',1)"
                              for i in range(first, min(first + 1000, self.args.count)))
            self.sql("INSERT INTO customers(id,name,email,password_hash,email_verified) VALUES " + values, False)
        values = ",".join(f"(UUID_TO_BIN('00000000-0000-4000-8000-{i:012}'),'Fixture',1000,{self.args.stock})"
                          for i in range(self.args.products))
        self.sql("INSERT INTO products(id,title,price_in_paise,stock_quantity) VALUES " + values, False)

    def observe(self):
        stats = docker("stats", "--no-stream", "--format", "{{.CPUPerc}} {{.MemUsage}}", *self.ids.values())
        usage = [line.split() for line in stats.splitlines()]
        cpu = sum(float(row[0][:-1]) for row in usage)
        ram = sum(float(row[1][:-3]) * (1024 if row[1].endswith("GiB") else 1) for row in usage)
        data = self.execute("driver", "curl", "-fsS", "--max-time", "4", "-K", "-",
                            "http://app:8080/actuator/prometheus",
                            data='header = "Authorization: Bearer ' + self.env["ACTUATOR_TOKEN"] + '"')
        def gauge(name):
            return sum(float(line.split()[-1]) for line in data.splitlines() if line.startswith(name + "{"))
        pool = gauge("hikaricp_connections_max")
        require(pool, "missing Hikari metrics")
        redis = self.execute("redis", "redis-cli", "info", "commandstats")
        ping = self.execute("redis", "redis-cli", "--latency", "--raw", "-i", "0.2")
        average_ms = float(ping.split()[2])
        fields = re.findall(r"calls=(\d+),usec=(\d+)", redis)
        usec = sum(int(y) for x, y in fields) / max(1, sum(int(x) for x, y in fields))
        backlog = self.sql("SELECT COUNT(*) FROM event_publication WHERE completion_date IS NULL")
        self.samples.append(dict(cpu_pct=cpu, memory_mib=ram, pool_pct=100*gauge("hikaricp_connections_active")/pool,
                                 redis_cmd_us=usec, redis_ping_ms=average_ms, backlog=int(backlog)))

    def interrupt(self):
        service = self.mode
        cid = self.ids[service]
        docker("pause", cid)
        try:
            if service == "redis":
                result = self.execute("driver", "curl", "-s", "-o", "/dev/null", "-w", "%{http_code}",
                                      "--max-time", "5", "-H", "Content-Type: application/json", "-d", "@-",
                                      "http://app:8080/api/v1/auth/login",
                                      data=json.dumps(dict(email="buyer0@example.test", password=self.env["PERF_PASSWORD"])))
                require(result == "503", "Redis outage expected 503, got " + result)
            else:
                require(not self.healthy(), "MySQL interruption did not affect health")
        finally:
            docker("unpause", cid)
        wait_for(service + " recovery", self.healthy)
        if service == "redis":
            time.sleep(11)  # allow the production breaker open interval to elapse
        print(service, "interruption observed, recovered", flush=True)

    def block_listener(self):
        # A table lock also locks referenced orders. Lock the empty guard index's
        # insertion gap instead, so checkout and the webhook can still commit.
        lock = sp.Popen(["docker", "exec", "-i", self.ids["mysql"], *self.mysql_cmd()],
                        stdin=sp.PIPE, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
        lock.stdin.write(b"SET TRANSACTION ISOLATION LEVEL REPEATABLE READ; START TRANSACTION; "
                         b"SELECT order_id FROM paid_order_cart_consumption FOR UPDATE; SELECT SLEEP(60);\n")
        lock.stdin.close()
        self.cleanup.callback(lock.wait, timeout=65)
        query = "SELECT ID FROM information_schema.processlist WHERE INFO='SELECT SLEEP(60)'"
        wait_for("guard lock", lambda: self.sql(query), 10)
        return int(self.sql(query))

    def recover(self, holder):
        require(self.sql("SELECT COUNT(*) FROM event_publication WHERE completion_date IS NULL") == "1",
                "no incomplete event before kill")
        docker("kill", self.ids["app"])
        self.sql(f"KILL CONNECTION {holder}", False)
        docker("start", self.ids["app"])
        wait_for("restart", self.healthy, 140)
        print("restarted with one incomplete publication", flush=True)

    def load(self):
        if self.mode in ("redis", "mysql"):
            self.interrupt()
        holder = self.block_listener() if self.mode == "restart" else None
        started = time.monotonic()
        with sp.Popen(["docker", "exec", self.ids["driver"], "k6", "run", "--quiet",
                       "--address=", "/perf/scenarios/purchase.js"], stdout=sp.PIPE, stderr=sp.PIPE, text=True) as p:
            try:
                while True:
                    try:
                        output, errors = p.communicate(timeout=1)
                        break
                    except sp.TimeoutExpired:
                        if not holder and (not self.samples or time.monotonic() - sampled >= 6):
                            self.observe()
                            sampled = time.monotonic()
                        require(time.monotonic() - started < self.args.seconds + 65, "load deadline")
                        require(free_mib() > 650, "host memory guard")
            finally:
                if p.poll() is None:
                    p.kill()
        for issue in sorted(set(re.findall(r"unexpected [a-z ]+ HTTP \d+", errors))):
            print(issue)
        require(output.startswith("{"), f"k6 failed ({p.returncode})")
        report = json.loads(output)
        if holder:
            self.recover(holder)
        self.observe()
        peaks = {k: round(max(s[k] for s in self.samples), 2) for k in self.samples[0]}
        print("sample peaks", len(self.samples), json.dumps(peaks), flush=True)
        print(json.dumps(report), flush=True)
        self.verify(report)
        require(p.returncode == 0, "k6 threshold or execution failure")

    def verify(self, report):
        wait_for("event drain", lambda: self.sql(
            "SELECT COUNT(*) FROM event_publication WHERE completion_date IS NULL") == "0", 60)
        events_per_payment = 2 if self.mode == "concurrent" else 1
        results = self.sql((ROOT / "scripts/purchase-checks.sql").read_text()
                           .replace("@initial", str(self.args.stock))
                           .replace("@products", str(self.args.products))
                           .replace("@events_per_payment", str(events_per_payment)))
        counts = {k: int(v) for k, v in (line.split("\t") for line in results.splitlines())}
        calls = self.execute("driver", "curl", "-fsS", "-H", "Content-Type: application/json",
                             "-d", '{"method":"POST","urlPath":"/v1/orders"}',
                             "http://mock:8080/__admin/requests/count")
        counts["creates"] = json.loads(calls)["count"]
        print("database", json.dumps(counts), flush=True)
        require(counts["creates"] == counts["orders"], "unexpected gateway create count")
        def count(name):
            return int(report[name].get("count", 0))
        paid = counts["paid"]
        logical = count("attempted") // (2 if self.mode == "idempotency" else 1)
        if self.mode != "restart":
            print(f"paid/s={paid/report['seconds']:.3f} ratio={paid/max(1,logical):.4f}", flush=True)
        require(not any(v for k, v in counts.items() if k.startswith("bad_")), "SQL invariant failed")
        require(counts["sessions"] == counts["buyers"] == count("login_ok"), "session isolation")
        require(counts["events"] == paid * events_per_payment, "event cardinality")
        require(counts["guards"] == counts["publications"] == paid, "publication or consumption count")
        require(counts["cancelled"] == int(self.mode == "reject"), "cancellation count")
        require(counts["pending"] == counts["reconcile"] == int(self.mode == "timeout"), "reservation count")
        require(counts["orders"] == paid + counts["cancelled"] + counts["pending"], "unexpected state")
        require(paid == (1 if self.mode == "restart" else count("completed")), "cart completion discrepancy")
        require(count("unexpected") == 0, "unexpected request failure")
        if self.mode == "soak":
            require(report["seconds"] >= self.args.seconds * .99 and paid > 0, "short soak")
        else:
            require(count("limited") + paid + count("business") + counts["cancelled"] + counts["pending"]
                    == self.args.count, "incomplete workload")
        if self.mode == "inventory":
            require(paid == min(self.args.stock, self.args.count), "inventory winners")
        if self.mode in ("reject", "timeout", "amount", "invalid"):
            require(count("faults") == self.args.count, "fault not observed")
        print("PASS", self.mode, flush=True)


def free_mib():
    return int(re.search(r"MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text())[1]) // 1024


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("scenario", choices=TARGETS)
    parser.add_argument("--count", type=int)
    parser.add_argument("--vus", type=int)
    parser.add_argument("--products", type=int, default=8)
    parser.add_argument("--stock", type=int)
    parser.add_argument("--delay", type=int, default=2)
    parser.add_argument("--seconds", type=int)
    parser.add_argument("--limits", choices=("production", "capacity"), default="capacity")
    a = parser.parse_args()
    n, v = TARGETS[a.scenario]
    a.vus = a.vus or min(v, a.count or v)
    a.seconds = a.seconds or (3600 if a.scenario == "soak" else max(120, (a.count or n) * 2))
    a.count = a.count or n or ((a.seconds + 1) * a.vus)
    if a.scenario == "inventory":
        a.products = 1
    a.stock = a.stock or (3 if a.scenario == "inventory" else a.count)
    require(0 < a.vus <= min(500, a.count) and 0 < a.products <= 1000 and a.stock > 0, "fixture range")
    require(0 < a.seconds <= 21600 and 0 <= a.delay <= 30 and a.count <= 100000, "load range")
    require(a.count == 1 or a.scenario not in ("timeout", "reject", "restart", "mysql", "redis"), "single fault only")
    require(free_mib() > 2600 + a.vus * 8, "insufficient free RAM for this stage")
    print(json.dumps(vars(a)), "available MiB", free_mib(), flush=True)
    with ExitStack() as cleanup:
        run = Run(a, cleanup)
        run.setup()
        run.load()


if __name__ == "__main__":
    try:
        main()
    except sp.TimeoutExpired:
        sys.exit("subprocess deadline")
    except RuntimeError as exc:
        sys.exit(str(exc))
