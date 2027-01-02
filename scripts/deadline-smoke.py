#!/usr/bin/env python3
"""Run after mvn clean verify: real deadline monitor and webhook publisher, no RabbitMQ or SMTP."""
import os,json,time,socket,subprocess,urllib.request,threading,http.server,pathlib,tempfile
root=pathlib.Path(__file__).resolve().parents[1]
jar=root/'scheduler-app/target/scheduler-app-0.24.0.jar'
assert jar.exists(), 'Run mvn clean verify first'
class AlertHandler(http.server.BaseHTTPRequestHandler):
    events=[]
    def do_POST(self):
        self.events.append((self.headers.get('Idempotency-Key'),json.loads(self.rfile.read(int(self.headers['Content-Length'])))))
        self.send_response(204);self.end_headers()
server=http.server.ThreadingHTTPServer(('127.0.0.1',0),AlertHandler)
threading.Thread(target=server.serve_forever,daemon=True).start()
port=server.server_port
with socket.socket() as sock:
    sock.bind(('127.0.0.1',0));app=sock.getsockname()[1]
env=dict(os.environ,SERVER_ADDRESS='127.0.0.1',SERVER_PORT=str(app),SCHEDULER_JDBC_URL='jdbc:h2:mem:deadline-smoke;DB_CLOSE_DELAY=-1',SCHEDULER_ENABLED='false',PUBLISHER_ENABLED='false',INITIALIZE_H2='true',HTTP_DISPATCH_ENABLED='false',OPENAPI_ENABLED='true',SPRING_DATASOURCE_DRIVER_CLASS_NAME='org.h2.Driver',SCHEDULER_DB_USER='sa',SCHEDULER_DB_PASSWORD='',DEADLINE_MONITOR_ENABLED='true',DEADLINE_POLL_MS='100',ALERT_PUBLISHER_ENABLED='true',ALERT_POLL_MS='100',HTTP_ALLOWED_ORIGINS=f'finance=http://127.0.0.1:{port}')
base=f'http://127.0.0.1:{app}'
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
def call(path,method='GET',body=None):
    data=json.dumps(body).encode() if body is not None else None
    with opener.open(urllib.request.Request(base+path,data=data,method=method,headers={'Content-Type':'application/json'}),timeout=10) as r:
        return json.loads(r.read() or b'null')
with tempfile.TemporaryDirectory(prefix='kalachakra-deadline-') as work, open(pathlib.Path(work)/'app.log','w+') as log:
    proc=subprocess.Popen(['java','-jar',str(jar)],env=env,stdout=log,stderr=subprocess.STDOUT,cwd=work)
    try:
        for i in range(80):
            try:
                if call('/actuator/health')['status']=='UP':break
            except Exception:pass
            if proc.poll() is not None:raise RuntimeError('App exited')
            time.sleep(.5)
        else:raise RuntimeError('Server not ready')
        spec=call('/v3/api-docs')
        assert sum(m in ['get','post','put','delete','patch'] for p in spec['paths'].values() for m in p)==50
        call('/api/tenants','POST',{'id':'finance'})
        call('/api/tenants/finance/groups','POST',{'id':'batch'})
        job='/api/tenants/finance/jobs'
        call(job,'POST',dict(id='report',groupId='batch',handler='echo',payload='hello',maxAttempts=1,cron='0 9 * * *',zone='UTC',policy='FIRE_ONCE',catchUpLimit=1,deadline=dict(reference='SCHEDULED_TIME',intervalSeconds=1,alertType='WEBHOOK',alertDestination=f'http://127.0.0.1:{port}/alerts')))
        id=call(job+'/report/trigger','POST')['id']
        for i in range(100):
            alerts=call(job+'/report/deadline-alerts')
            if alerts and alerts[0]['deliveryStatus']=='SENT':break
            time.sleep(.1)
        else:raise RuntimeError('Alert not delivered')
        assert len(AlertHandler.events)==1,AlertHandler.events
        assert AlertHandler.events[0][0]=='deadline-'+id
        assert AlertHandler.events[0][1]['executionId']==id
        assert call(job+'/report/executions')[0]['status']=='PENDING'
        print('PASS: real server lifecycle, 50 OpenAPI operations, pending execution breached, webhook accepted once, audit SENT')
    except Exception:
        log.seek(0);print(log.read()[-6000:]);raise
    finally:
        proc.terminate()
        try:proc.wait(timeout=12)
        except subprocess.TimeoutExpired:proc.kill();proc.wait()
        server.shutdown()
