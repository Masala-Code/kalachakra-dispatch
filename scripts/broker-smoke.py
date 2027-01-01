#!/usr/bin/env python3
"""End-to-end executable smoke against a disposable RabbitMQ broker.

Requires NATIVECRON_TEST_AMQP_URI, built JARs and a disposable vhost/broker.
Creates random tenant queues; remove the disposable vhost after the test.
"""
import json, os, pathlib, secrets, socket, subprocess, tempfile, time, urllib.request, uuid

root = pathlib.Path(__file__).resolve().parents[1]
app = root / "scheduler-app/target/scheduler-app-0.24.0.jar"
executor = root / "tenant-executor/target/tenant-executor-0.24.0-exec.jar"
uri = os.environ["NATIVECRON_TEST_AMQP_URI"]
tenant = "smoke-" + uuid.uuid4().hex[:10]
token = secrets.token_hex(32)
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
base = f"http://127.0.0.1:{port}"
route = f"/api/tenants/{tenant}"
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

def api(path, body=None, method=None):
    req = urllib.request.Request(base + path,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json"}, method=method)
    with opener.open(req, timeout=5) as response:
        raw = response.read()
        return json.loads(raw) if raw else None

def wait_for(fn, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            value = fn()
            if value:
                return value
        except (OSError, ValueError):
            pass
        time.sleep(.25)
    raise RuntimeError("Condition timed out")

def execution(job):
    rows = api(route + f"/jobs/{job}/executions")
    return rows[0] if rows else {}

def terminal(job, status):
    row = execution(job)
    return row if row.get("status") == status else None

with tempfile.TemporaryDirectory(prefix="kalachakra-broker-") as workdir:
    work = pathlib.Path(workdir)
    processes, handles = [], []
    def launch(jar, name, env):
        log = (work / (name + ".log")).open("w")
        handles.append(log)
        proc = subprocess.Popen(["java", "-jar", str(jar)], cwd=work,
            stdout=log, stderr=subprocess.STDOUT, env=env)
        processes.append(proc)
        return proc
    try:
        common = dict(os.environ, AMQP_URI=uri, KALACHAKRA_LOG_LEVEL="DEBUG",
                      RABBIT_QUORUM=os.environ.get("RABBIT_QUORUM", "true"))
        launch(app, "server", dict(common, SERVER_PORT=str(port),
            SERVER_ADDRESS="127.0.0.1", SCHEDULER_ENABLED="false",
            PUBLISHER_ENABLED="true", SCHEDULER_POLL_MS="100",
            SCHEDULER_JDBC_URL="jdbc:h2:mem:broker-smoke;DB_CLOSE_DELAY=-1",
            SPRING_APPLICATION_JSON=json.dumps({"kalachakra":{"executor-tokens":{tenant:token}}})))
        wait_for(lambda: api("/actuator/health").get("status") == "UP")
        api("/api/tenants", {"id":tenant})
        for group in ("linux","windows"):
            api(route + "/groups", {"id":group})
        for job,group,handler,attempts in (("success","linux","echo",1),
                ("failure","linux","not-registered",2),("isolated","windows","noop",1)):
            api(route + "/jobs", {"id":job,"groupId":group,"handler":handler,
                "payload":"hello","maxAttempts":attempts,"cron":"0 9 * * *",
                "zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1})
            api(route + f"/jobs/{job}/trigger", method="POST")
        def start_executor(group):
            return launch(executor, group, dict(common, EXECUTION_API_URL=base,
                TENANT_ID=tenant, EXECUTOR_TOKEN=token, EXECUTOR_QUEUE=f"kalachakra.{tenant}.{group}",
                EXECUTOR_SLOTS="2", EXECUTOR_RETRY_DELAY_SECONDS="2"))
        start_executor("linux")
        assert wait_for(lambda:terminal("success","SUCCEEDED"))["attempts"] == 1
        failed = wait_for(lambda:terminal("failure","FAILED"))
        assert failed["attempts"] == 2
        attempts = api(route + f"/jobs/failure/executions/{failed['id']}/attempts")
        assert [a["status"] for a in attempts] == ["RETRY","FAILED"]
        assert attempts[1]["startedAt"] - attempts[0]["finishedAt"] >= 1500
        assert execution("isolated")["status"] == "PENDING"
        start_executor("windows")
        assert wait_for(lambda:terminal("isolated","SUCCEEDED"))["attempts"] == 1
        # Verify application diagnostics are emitted in both actual deployables.
        success = execution("success")
        wait_for(lambda: "outbox_sent executionId="+success["id"] in (work/"server.log").read_text())
        wait_for(lambda: "execution_outcome_committed executionId="+failed["id"] in (work/"linux.log").read_text())
        wait_for(lambda: "broker_dlq_transfer_confirmed executionId="+failed["id"] in (work/"linux.log").read_text())
        for logfile in (work/"server.log",work/"linux.log",work/"windows.log"):
            assert token not in logfile.read_text(), "Bearer token must not be logged"
        print("PASS: actual server and executor JARs, outbox publication, tenant group isolation, "
              "delayed retry with two audited attempts, final failure, successful execution and correlated logs without bearer tokens")
    except Exception:
        for log in work.glob("*.log"):
            print(f"--- {log.name} ---\n{log.read_text()[-6000:]}")
        raise
    finally:
        for proc in reversed(processes):
            if proc.poll() is None: proc.terminate()
        for proc in processes:
            try: proc.wait(timeout=15)
            except subprocess.TimeoutExpired: proc.kill(); proc.wait()
        for handle in handles: handle.close()
