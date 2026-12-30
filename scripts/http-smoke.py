#!/usr/bin/env python3
"""Exercise the packaged HTTP-only scheduler using a disposable local HTTP server."""
import http.server
import json
import os
import pathlib
import socket
import subprocess
import tempfile
import threading
import time
import urllib.request

root = pathlib.Path(__file__).resolve().parents[1]
jar = root / "scheduler-app/target/scheduler-app-0.23.0.jar"
seen = []
class Endpoint(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
        seen.append((self.path, self.headers.get("Idempotency-Key")))
        self.send_response(204 if self.path == "/ok" else 400)
        self.end_headers()
    def log_message(self, *args):
        pass

with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Endpoint) as endpoint:
    thread = threading.Thread(target=endpoint.serve_forever, daemon=True)
    thread.start()
    origin = f"http://127.0.0.1:{endpoint.server_port}"
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}"
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    def api(path, body=None, method=None, auth=None):
        req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None,
            headers={"Content-Type":"application/json", **({"Authorization":auth} if auth else {})}, method=method)
        with opener.open(req, timeout=3) as r:
            raw = r.read()
            return json.loads(raw) if raw else None
    def wait(fn):
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            try:
                result = fn()
                if result: return result
            except (OSError, ValueError):
                pass
            time.sleep(.2)
        raise RuntimeError("Timed out")
    with tempfile.TemporaryDirectory(prefix="kalachakra-http-") as work:
        log = pathlib.Path(work) / "server.log"
        env = dict(os.environ, SERVER_PORT=str(port), SERVER_ADDRESS="127.0.0.1",
            SCHEDULER_JDBC_URL="jdbc:h2:mem:http-smoke;DB_CLOSE_DELAY=-1",
            SCHEDULER_DB_USER="sa", SCHEDULER_DB_PASSWORD="", INITIALIZE_H2="true",
            SCHEDULER_ENABLED="false", PUBLISHER_ENABLED="false",
            HTTP_DISPATCH_ENABLED="true", HTTP_ALLOWED_ORIGINS="finance="+origin,
            HTTP_DISPATCH_WORKERS="2", HTTP_DISPATCH_POLL_MS="100",
            SPRING_APPLICATION_JSON=json.dumps({"kalachakra":{"event-tokens":{"finance":"event-smoke-token-not-for-production-123456"}}}))
        with log.open("w") as out:
            proc = subprocess.Popen(["java","-jar",str(jar)], cwd=work, env=env, stdout=out, stderr=subprocess.STDOUT)
            try:
                wait(lambda: api("/actuator/health").get("status")=="UP")
                api("/api/tenants", {"id":"finance"})
                for job, status in (("ok","SUCCEEDED"),("bad","FAILED")):
                    path = "/api/tenants/finance/jobs"
                    api(path, {"id":job,"dispatchType":"HTTP","http":{"url":origin+"/"+job,
                        "method":"POST","timeoutSeconds":5},"cron":"0 0 1 1 *","zone":"UTC",
                        "policy":"FIRE_ONCE","catchUpLimit":1,"maxAttempts":1})
                    assert api(path+"/"+job+"/dispatch")["dispatchType"]=="HTTP"
                    fire = api(path+"/"+job+"/trigger",method="POST")
                    def terminal():
                        rows=api(path+"/"+job+"/executions")
                        return rows[0] if rows and rows[0]["status"]==status else None
                    execution=wait(terminal)
                    assert execution["id"]==fire["id"] and execution["attempts"]==1
                    assert execution["dispatchType"]=="HTTP"
                    assert ("/"+job,fire["id"]) in seen
                # Trigger a third invocation by an external event while the scheduler loop is disabled.
                api(path, {"id":"event","dispatchType":"HTTP","http":{"url":origin+"/ok",
                    "method":"POST","timeoutSeconds":5},"triggerType":"EVENT",
                    "eventName":"FILE_RECEIVED","zone":"UTC","maxAttempts":1})
                token="Bearer event-smoke-token-not-for-production-123456"
                event_path="/api/tenants/finance/events"
                notification={"eventId":"FILE-001","eventName":"FILE_RECEIVED","source":"smoke"}
                receipt=api(event_path,notification,auth=token)
                assert receipt["receipt"]["triggeredJobs"]==1 and not receipt["duplicate"]
                assert api(event_path,notification,auth=token)["duplicate"]
                def event_terminal():
                    rows=api(event_path+"/FILE-001",auth=token)["executions"]
                    return rows[0] if rows and rows[0]["status"]=="SUCCEEDED" else None
                event_execution=wait(event_terminal)
                assert ("/ok",event_execution["executionId"]) in seen
                assert len(seen)==3
                print("PASS: authenticated event triggered HTTP dispatch with scheduler and MQ disabled; duplicate did not fire")
                print("PASS: packaged scheduler HTTP-only dispatch, success/failure, execution tracking and idempotency header")
            except Exception:
                print(log.read_text()[-8000:])
                raise
            finally:
                proc.terminate()
                try: proc.wait(timeout=15)
                except subprocess.TimeoutExpired: proc.kill();proc.wait()
                endpoint.shutdown()
