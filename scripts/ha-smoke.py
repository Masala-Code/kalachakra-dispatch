#!/usr/bin/env python3
"""Local two-JVM failover smoke test using a separate H2 TCP DB; no broker."""
import json, os, pathlib, socket, subprocess, tempfile, time, urllib.request, sys
root=pathlib.Path(__file__).resolve().parents[1]
app=root/"scheduler-app/target/scheduler-app-0.22.0.jar"
h2=os.getenv("H2_JAR")
if not h2:
    candidates=sorted(pathlib.Path.home().glob(".m2/repository/com/h2database/h2/*/h2-*.jar"))
    if not candidates: sys.exit("Set H2_JAR to the H2 driver jar")
    h2=str(candidates[-1])
if not app.exists(): sys.exit("Build first: mvn clean verify")
def port():
    with socket.socket() as s:
        s.bind(("127.0.0.1",0));return s.getsockname()[1]
def wait_until(fn,seconds=45):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        try:
            value=fn()
            if value:return value
        except (OSError,ValueError):pass
        time.sleep(.25)
    raise RuntimeError("Timed out waiting for condition")
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
def api(p,path,data=None,method=None):
    req=urllib.request.Request(f"http://127.0.0.1:{p}{path}",data=json.dumps(data).encode() if data is not None else None,headers={"Content-Type":"application/json"},method=method)
    with opener.open(req,timeout=3) as r:
        raw=r.read();return json.loads(raw) if raw else None
def ready(p):return api(p,"/actuator/health").get("status")=="UP"
def force_due(url,job):
    subprocess.run(["java","-cp",h2,"org.h2.tools.Shell","-url",url,"-user","sa","-password","","-sql",f"UPDATE schedules SET next_fire=0 WHERE id='finance.{job}'"],check=True,capture_output=True,text=True)
def add_job(p,job):
    api(p,"/api/tenants/finance/jobs",{"id":job,"groupId":"linux","handler":"noop","payload":"{}","maxAttempts":2,"cron":"0 0 1 1 *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1})
    api(p,f"/api/tenants/finance/jobs/{job}/calendars",{"mode":"AND","include":["india","uk"],"rule":"BUSINESS_DAY"},method="PUT")
def fires(p,job):return api(p,f"/api/tenants/finance/jobs/{job}/executions")
with tempfile.TemporaryDirectory(prefix="kalachakra-ha-") as work:
    work=pathlib.Path(work);procs=[];logs=[]
    def launch(args,name,env=None):
        log=open(work/(name+".log"),"w");logs.append(log)
        p=subprocess.Popen(args,stdout=log,stderr=subprocess.STDOUT,env=env);procs.append(p);return p
    try:
        dp,p1,p2=port(),port(),port()
        database=launch(["java","-cp",h2,"org.h2.tools.Server","-tcp","-tcpPort",str(dp),"-ifNotExists","-baseDir",str(work)],"database")
        wait_until(lambda: socket.create_connection(("127.0.0.1",dp),timeout=1).close() is None)
        url=f"jdbc:h2:tcp://127.0.0.1:{dp}/./platform"
        base=dict(os.environ,SCHEDULER_JDBC_URL=url,SCHEDULER_DB_USER="sa",SCHEDULER_DB_PASSWORD="",SCHEDULER_ENABLED="true",PUBLISHER_ENABLED="false",SCHEDULER_POLL_MS="100",DB_POOL_SIZE="4",SERVER_ADDRESS="127.0.0.1")
        a=launch(["java","-jar",str(app)],"node-a",dict(base,SERVER_PORT=str(p1)))
        wait_until(lambda:ready(p1))
        b=launch(["java","-jar",str(app)],"node-b",dict(base,SERVER_PORT=str(p2)))
        wait_until(lambda:ready(p2))
        api(p1,"/api/tenants",{"id":"finance"});api(p1,"/api/tenants/finance/groups",{"id":"linux"})
        for calendar in ("india","uk"):
            api(p1,"/api/tenants/finance/calendars",{"id":calendar,"workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"],"fiscalYearStartMonth":1})
        add_job(p1,"before");force_due(url,"before");wait_until(lambda:len(fires(p2,"before"))==1)
        time.sleep(1);assert len(fires(p2,"before"))==1
        a.kill();a.wait(timeout=10)
        add_job(p2,"after");force_due(url,"after");wait_until(lambda:len(fires(p2,"after"))==1)
        time.sleep(1);assert len(fires(p2,"after"))==1
        print("PASS: two active JVMs, one shared TCP database, composed calendars, one fire per occurrence; surviving JVM scheduled after abrupt peer termination")
    except Exception:
        for path in work.glob("*.log"):
            print(f"--- {path.name} ---",path.read_text()[-6000:])
        raise
    finally:
        for p in reversed(procs):
            if p.poll() is None:p.terminate()
        for p in procs:
            try:p.wait(timeout=5)
            except subprocess.TimeoutExpired:p.kill();p.wait()
        for log in logs:log.close()
