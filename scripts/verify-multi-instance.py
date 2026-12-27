"""Run after packaging the Boot jar. Uses only Python stdlib and local Docker images."""
import concurrent.futures
import contextlib
import http.client
import json
import os
import secrets
import select
import socket
import socketserver
import subprocess
import threading
import time
import urllib.parse

HOST = "127.0.0.1"
JAR = "target/demo-0.0.1-SNAPSHOT.jar"
ports = {}
apps = {}
gates = {}
count = 0
email = "customer@example.test"
password = secrets.token_hex(16)


def check(ok, detail):
    if not ok:
        raise RuntimeError(detail)


def wait(probe, label, seconds=20):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            result = probe()
            if result:
                return result
        except (OSError, http.client.HTTPException, subprocess.CalledProcessError):
            pass
        time.sleep(.15)
    raise RuntimeError("Timeout waiting for " + label)


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=25,
                                   stderr=subprocess.DEVNULL).strip()


def container(image, *expose, env=None):
    args = ["docker", "run", "--pull=never", "-d", "--rm"]
    for p in expose:
        args += ["-p", f"{HOST}::{p}"]
    for key in env or {}:
        args += ["-e", key]
    cid = subprocess.check_output([*args, image], env={**os.environ, **(env or {})},
                                  text=True, timeout=30).strip()
    cleanup.callback(docker, "rm", "-f", cid)
    for p in expose:
        ports[p] = int(docker("port", cid, str(p)).split(":")[-1])
    print(image, cid[:12], {p: ports[p] for p in expose})
    return cid


def sql(query):
    return docker("exec", db, "sh", "-c",
                  'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -h127.0.0.1 -uverify -NBe "$1" ecommerce',
                  "sql", query)


def request(port, path, body=None, headers=None):
    with contextlib.closing(http.client.HTTPConnection(HOST, port, timeout=5)) as conn:
        conn.request("GET" if body is None else "POST", path,
                     None if body is None else json.dumps(body), headers or {})
        response = conn.getresponse()
        return response.status, response.read(), response.getheader("Set-Cookie")


def inbox(path="messages"):
    status, body, _ = request(ports[8025], "/api/v1/" + path)
    check(status == 200, "Mailpit API failed")
    return json.loads(body)


def link(subject):
    msg = wait(lambda: next((m for m in inbox()["messages"] if m["Subject"] == subject
                            and m["To"][0]["Address"] == email), None), subject)
    body = inbox("message/" + msg["ID"])["Text"].strip()
    return urllib.parse.parse_qs(urllib.parse.urlsplit(body).query)["token"][0]


# Hold SMTP before greeting so two concurrent row claims are observable.
class Relay(socketserver.BaseRequestHandler):
    def handle(self):
        self.server.entered.set()
        if not self.server.release.wait(100):
            return
        with socket.create_connection((HOST, ports[1025]), 5) as upstream:
            while True:
                ready = select.select([upstream, self.request], [], [], 10)[0]
                if not ready:
                    return
                for src in ready:
                    data = src.recv(8192)
                    if not data:
                        return
                    (upstream if src is self.request else self.request).sendall(data)


def stop(proc):
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(8)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(5)


def start(node):
    if node not in gates:
        relay = cleanup.enter_context(socketserver.ThreadingTCPServer((HOST, 0), Relay))
        relay.daemon_threads = True
        relay.entered = threading.Event()
        relay.release = threading.Event()
        relay.release.set()
        threading.Thread(target=relay.serve_forever, daemon=True).start()
        cleanup.callback(relay.shutdown)
        gates[node] = relay
        with socket.socket() as s:
            s.bind((HOST, 0))
            ports[node] = s.getsockname()[1]
    settings = dict(env, SPRING_MAIL_PORT=str(gates[node].server_address[1]),
                    EMAIL_FROM_ADDRESS=node.lower()+"@example.test")
    proc = subprocess.Popen(["java", "-Xmx384m", "-jar", JAR, "--server.address="+HOST,
                             "--server.port="+str(ports[node]), "--app.email.delivery-interval=500ms"],
                            env=settings, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    cleanup.callback(stop, proc)
    apps[node] = proc

    def drain():
        for line in proc.stdout:
            if "APPLICATION FAILED" in line or "Caused by:" in line:
                print(node, line.split("Caused by:")[-1].strip().split(":")[0][:90])
    threading.Thread(target=drain, daemon=True).start()

    def healthy():
        check(proc.poll() is None, node+" JVM exited")
        status, data, _ = request(ports[node], "/actuator/health")
        return status == 200 and json.loads(data)["status"] == "UP"
    wait(healthy, node+" health", 80)
    print(node, proc.pid, ports[node], "UP")


def call(node, action, body=None, session=None, expected=200):
    global count
    headers = {"Content-Type": "application/json"}
    if session:
        if action != "refresh":
            headers["Authorization"] = "Bearer " + session[0]
        if action in ("refresh", "logout"):
            headers["Cookie"] = session[1]
    if action == "cart":
        path = "/api/v1/cart"
    else:
        path = "/api/v1/auth/" + action
        body = body or {}
        count += 1
    status, data, cookie = request(ports[node], path, body, headers)
    print(node, action, status)
    if expected is not None:
        check(status == expected, node+" "+action+" expected "+str(expected))
    if status == 200 and action in ("login", "refresh"):
        return json.loads(data)["token"], cookie.split(";")[0]
    return status


def login(node, secret=password, expected=200):
    return call(node, "login", dict(email=email, password=secret), expected=expected)


def denied(*sessions):
    for node in "AB":
        for session in sessions:
            for action in ("cart", "refresh"):
                call(node, action, session=session, expected=401)


def register(node, address):
    call(node, "register", dict(name="Example", email=address, password=password), expected=201)


def exercise():
    register("A", email)
    call("B", "verify-email", dict(token=link("Verify your email")))
    initial = login("A")
    call("B", "cart", session=initial)
    rotated = call("B", "refresh", session=initial)
    call("A", "cart", session=initial, expected=401)
    call("A", "cart", session=rotated)
    device = login("B")
    barrier = threading.Barrier(2, timeout=5)

    def race(node):
        barrier.wait()
        return call(node, "refresh", session=rotated, expected=None)
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        results = list(pool.map(race, "AB"))
    check(results.count(401) == 1, "refresh race")
    winner = next(x for x in results if isinstance(x, tuple))
    live = sql("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL")
    print("After race, durable live sessions", live)
    check(live == "1", "replay did not commit")
    checks = [call("A", "cart", session=winner, expected=None),
              call("B", "cart", session=device, expected=None),
              call("B", "refresh", session=winner, expected=None)]
    check(checks == [401, 200, 401], "replay isolation or durability failed")
    parent = login("A")
    child = call("B", "refresh", session=parent)
    call("A", "refresh", session=parent, expected=401)
    denied(child)
    device = call("A", "refresh", session=device)
    other = login("B")
    call("A", "logout", session=device)
    call("B", "cart", session=device, expected=401)
    call("B", "refresh", session=device, expected=401)
    call("A", "cart", session=other)
    third = login("A")
    call("B", "logout-all", session=other)
    denied(other, third)
    first, second = login("A"), login("B")
    call("A", "forgot-password", dict(email=email))
    new = secrets.token_hex(16)
    call("B", "reset-password", dict(token=link("Reset your password"), password=new))
    for node in "AB":
        login(node, password, 401)
    denied(first, second)
    valid = login("A", new)
    login("B", new)

    for gate in gates.values():
        gate.entered.clear()
        gate.release.clear()
    register("A", "one@example.test")
    register("B", "two@example.test")
    for gate in gates.values():
        check(gate.entered.wait(8), "workers did not overlap")
    pending = "SELECT COUNT(*) FROM email_outbox WHERE sent_at IS NULL"
    check(sql(pending) == "2", "expected two pending")
    print("Both workers connected, 2 pending")
    apps["A"].kill()
    apps["A"].wait(5)
    gates["A"].release.set()
    start("A")
    wait(lambda: sql(pending) == "1", "restarted worker")
    gates["B"].release.set()
    wait(lambda: sql(pending) == "0", "other worker")
    messages = wait(lambda: inbox()["messages"] if inbox()["total"] >= 4 else None, "delivery")
    workers = [m for m in messages if m["To"][0]["Address"] != email]
    check(sorted(m["To"][0]["Address"] for m in workers) == ["one@example.test", "two@example.test"]
          and sorted(m["From"]["Address"] for m in workers) == ["a@example.test", "b@example.test"],
          "outbox recipients or senders")
    print("4 messages, both senders, 0 pending")
    denied(first, winner)
    for node in "AB":
        call(node, "cart", session=valid)
    valid = call("A", "refresh", session=valid)
    call("B", "cart", session=valid)
    while count < 64:
        call("AB"[count % 2], "forgot-password", dict(email="absent@example.test"))
    for node in "AB":
        call(node, "forgot-password", dict(email="absent@example.test"), expected=429)
    print("PASS shared capacity 64")


with contextlib.ExitStack() as cleanup:
    mysql = dict(MYSQL_USER="verify", MYSQL_PASSWORD=secrets.token_hex(24), MYSQL_DATABASE="ecommerce")
    db = container("mysql:8.4", 3306, env=dict(mysql, MYSQL_RANDOM_ROOT_PASSWORD="yes"))
    redis = container("redis:7.4-alpine", 6379)
    container("axllent/mailpit:v1.21.8", 8025, 1025)
    wait(lambda: sql("SELECT 1") == "1", "mysql", 60)
    wait(lambda: docker("exec", redis, "redis-cli", "ping") == "PONG", "redis")
    wait(inbox, "Mailpit")
    env = dict(mysql, PATH=os.environ["PATH"], MYSQL_HOST=HOST, REDIS_HOST=HOST,
               MYSQL_PORT=str(ports[3306]), REDIS_PORT=str(ports[6379]),
               SPRING_MAIL_HOST=HOST, EMAIL_PROVIDER="smtp", RATE_LIMIT_AUTH_REQUESTS_PER_MINUTE="64",
               RATE_LIMIT_REFILL_PERIOD="24h", MANAGEMENT_TRACING_ENABLED="false")
    for key in ("JWT_SECRET", "EMAIL_ENCRYPTION_KEY", "RAZORPAY_KEY_ID", "RAZORPAY_KEY_SECRET",
                "RAZORPAY_WEBHOOK_SECRET", "ACTUATOR_TOKEN", "OPERATOR_TOKEN"):
        env[key] = secrets.token_hex(32)
    start("A")
    start("B")
    try:
        exercise()
    finally:
        for gate in gates.values():
            gate.release.set()
