#!/usr/bin/env python3
"""Start the actual executable, verify Swagger endpoints, export portable OpenAPI JSON."""
import json, os, pathlib, socket, subprocess, tempfile, time, urllib.request

root=pathlib.Path(__file__).resolve().parents[1]
jar=root/"scheduler-app/target/scheduler-app-0.22.0.jar"
with socket.socket() as s:
    s.bind(("127.0.0.1",0))
    port=s.getsockname()[1]
base=f"http://127.0.0.1:{port}"
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
def fetch(path):
    with opener.open(base+path,timeout=10) as r:return r.read()
with tempfile.TemporaryDirectory(prefix="kalachakra-openapi-") as work:
    log=pathlib.Path(work)/"app.log"
    env=dict(os.environ,SERVER_ADDRESS="127.0.0.1",SERVER_PORT=str(port),
        SCHEDULER_JDBC_URL="jdbc:h2:mem:openapi-smoke;DB_CLOSE_DELAY=-1",
        SCHEDULER_ENABLED="false",PUBLISHER_ENABLED="false",INITIALIZE_H2="true",
        OPENAPI_ENABLED="true",SWAGGER_UI_ENABLED="true")
    with log.open("w") as out:
        proc=subprocess.Popen(["java","-jar",str(jar)],stdout=out,stderr=subprocess.STDOUT,env=env,cwd=work)
        try:
            for _ in range(120):
                try:
                    if json.loads(fetch("/actuator/health"))["status"]=="UP":break
                except (OSError,ValueError):pass
                if proc.poll() is not None:raise RuntimeError("Server stopped")
                time.sleep(.5)
            else:raise RuntimeError("Server did not become healthy")
            spec=json.loads(fetch("/v3/api-docs"))
            ops=sum(1 for p in spec["paths"].values() for m in p if m in ("get","post","put","patch","delete"))
            assert ops==44,ops
            assert b"swagger" in fetch("/swagger-ui.html").lower()
            assert b"openapi:" in fetch("/v3/api-docs.yaml")
            assert spec["components"]["securitySchemes"]["tenantBearer"]["scheme"]=="bearer"
            # Portable copy for importing into local tools, not the smoke test's transient port.
            spec["servers"]=[{"url":"http://localhost:8080","description":"Default local Kalachakra server"}]
            (root/"docs/openapi.json").write_text(json.dumps(spec,indent=2)+"\n")
            print("PASS: executable served Swagger UI, JSON/YAML and all 44 operations; portable OpenAPI JSON exported")
        except Exception:
            print(log.read_text()[-6000:]);raise
        finally:
            if proc.poll() is None:proc.terminate()
            try:proc.wait(timeout=10)
            except subprocess.TimeoutExpired:proc.kill();proc.wait()
