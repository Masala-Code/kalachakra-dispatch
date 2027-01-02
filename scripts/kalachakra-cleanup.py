#!/usr/bin/env python3
"""Clean generated Kalachakra load-test tenants in local PostgreSQL and RabbitMQ.

Dry run by default. Stop ALL Kalachakra server instances and tenant executors
first. RabbitMQ and PostgreSQL must remain running. No global purge, TRUNCATE,
DROP or CASCADE is used. Requires Python 3 and psql.
"""

import argparse
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

# Matches the tenant ID produced by the supplied load-generation script:
# loadtest- + UTC timestamp with microseconds (YYYYMMDDHHMMSSffffff).
TENANT_RE = re.compile(r"loadtest-[0-9]{20}\Z")
BROKER_RE = re.compile(r"kalachakra\.(loadtest-[0-9]{20})\..+\Z")
SCHEMA_RE = re.compile(r"[A-Za-z_][A-Za-z0-9_]*\Z")

def parse_args():
    p = argparse.ArgumentParser(description=__doc__)
    scope = p.add_mutually_exclusive_group(required=True)
    scope.add_argument("--all-loadtests", action="store_true",
                       help="select all generated load-test tenants")
    scope.add_argument("--tenant", action="append",
                       help="exact generated tenant ID; repeat for multiple")
    p.add_argument("--apply", action="store_true", help="delete after confirmation")
    p.add_argument("--db", default=os.getenv("PGDATABASE", "postgres"))
    p.add_argument("--db-user", default=os.getenv("PGUSER", "postgres"))
    p.add_argument("--db-port", type=int, default=int(os.getenv("PGPORT", "5432")))
    p.add_argument("--schema", default="public")
    p.add_argument("--rabbit-port", type=int, default=15672)
    p.add_argument("--rabbit-user", default=os.getenv("RABBITMQ_USER", "guest"))
    p.add_argument("--vhost", default="/")
    a = p.parse_args()
    if not SCHEMA_RE.fullmatch(a.schema):
        p.error("Use a simple PostgreSQL schema identifier.")
    if any(not TENANT_RE.fullmatch(t) for t in (a.tenant or [])):
        p.error("Only loadtest- followed by exactly 20 digits is allowed.")
    if not 1 <= a.db_port <= 65535 or not 1 <= a.rabbit_port <= 65535:
        p.error("Invalid port.")
    return a

class Cleanup:
    def __init__(self, a):
        self.a = a
        self.root = "http://127.0.0.1:" + str(a.rabbit_port) + "/api"
        self.vhost = urllib.parse.quote(a.vhost, safe="")
        password = os.getenv("RABBITMQ_PASSWORD", "guest")
        self.auth = "Basic " + base64.b64encode(
            (a.rabbit_user + ":" + password).encode()
        ).decode()

    def sql(self, sql):
        # Explicit local endpoint; no remote host or URI input.
        if not shutil.which("psql"):
            raise RuntimeError("psql not found. Install PostgreSQL client tools and add psql to PATH.")
        if any(c in self.a.db for c in "=:/") or not self.a.db:
            raise RuntimeError("--db must be a plain database name, not a connection string.")
        env = os.environ.copy()
        # Prevent libpq service/hostaddr settings redirecting the cleanup.
        for var in ("PGSERVICE", "PGSERVICEFILE", "PGHOSTADDR", "PGOPTIONS"):
            env.pop(var, None)
        command = ["psql", "-X", "-w", "-q", "-A", "-t", "-v", "ON_ERROR_STOP=1",
                   "-h", "127.0.0.1", "-p", str(self.a.db_port),
                   "-U", self.a.db_user, "-d", self.a.db]
        prefix = 'SET search_path TO "' + self.a.schema + '";\n'
        proc = subprocess.run(command, input=prefix + sql, text=True,
                              capture_output=True, env=env)
        if proc.returncode:
            raise RuntimeError("PostgreSQL: " + proc.stderr.strip())
        return proc.stdout.strip()

    def rabbit(self, path, method="GET"):
        req = urllib.request.Request(self.root + path, method=method,
                                     headers={"Authorization": self.auth})
        # Do not follow redirects to another host or use an HTTP proxy.
        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
        try:
            with opener.open(req, timeout=30) as response:
                body = response.read()
                return json.loads(body) if body else None
        except urllib.error.HTTPError as exc:
            # Retrying cleanup after a partial failure is safe for absent objects.
            if method == "DELETE" and exc.code == 404:
                print("Already absent:", path)
                return None
            raise RuntimeError(f"RabbitMQ HTTP {exc.code}: {path}") from exc

    def inventory(self):
        db_ids = self.sql(
            "SELECT id FROM tenants WHERE id ~ '^loadtest-[0-9]{20}$' ORDER BY id;"
        ).splitlines()
        queues = self.rabbit("/queues/" + self.vhost)
        exchanges = self.rabbit("/exchanges/" + self.vhost)
        if not isinstance(queues, list) or not isinstance(exchanges, list):
            raise RuntimeError("RabbitMQ did not return a complete list of queues/exchanges.")
        broker_ids = {m.group(1) for obj in queues + exchanges
                      if (m := BROKER_RE.fullmatch(obj.get("name", "")))}
        available = set(db_ids) | broker_ids
        selected = set(self.a.tenant or available)
        # Never interpolate anything into SQL until validated.
        if any(not TENANT_RE.fullmatch(t) for t in selected):
            raise RuntimeError("Unexpected tenant identifier; refusing cleanup.")
        selected = sorted(selected)
        prefix = tuple(f"kalachakra.{t}." for t in selected)
        queues = sorted((q for q in queues if q["name"].startswith(prefix)),
                        key=lambda q: q["name"])
        # Kalachakra uses a single named dispatch exchange per tenant.
        names = {f"kalachakra.{t}.dispatch" for t in selected}
        exchanges = sorted((x["name"] for x in exchanges if x["name"] in names))
        return selected, queues, exchanges

    @staticmethod
    def scope_sql(ids):
        # IDs validated against TENANT_RE; safe SQL literals, no free-form input.
        if not ids or any(not TENANT_RE.fullmatch(t) for t in ids):
            raise RuntimeError("Empty or invalid cleanup scope.")
        values = ",".join("('" + t + "')" for t in ids)
        return f"""
CREATE TEMP TABLE cleanup_tenants(id text PRIMARY KEY) ON COMMIT DROP;
INSERT INTO cleanup_tenants VALUES {values};
CREATE TEMP TABLE cleanup_schedules ON COMMIT DROP AS
    SELECT schedule_id AS id FROM jobs WHERE tenant_id IN (SELECT id FROM cleanup_tenants);
CREATE TEMP TABLE cleanup_calendars ON COMMIT DROP AS
    SELECT b.id FROM business_calendars b
    WHERE EXISTS (SELECT 1 FROM cleanup_tenants t WHERE starts_with(b.id,t.id||'.'));
CREATE TEMP TABLE cleanup_executions ON COMMIT DROP AS
    SELECT id FROM executions WHERE schedule_id IN (SELECT id FROM cleanup_schedules);
-- Abort if a calendar is unexpectedly shared with an unselected schedule.
DO $cleanup$
BEGIN
    IF EXISTS (
        SELECT 1 FROM schedules s WHERE s.calendar_id IN (SELECT id FROM cleanup_calendars)
        AND s.id NOT IN (SELECT id FROM cleanup_schedules)
    ) OR EXISTS (
        SELECT 1 FROM schedule_calendar_members m
        WHERE m.calendar_id IN (SELECT id FROM cleanup_calendars)
        AND m.schedule_id NOT IN (SELECT id FROM cleanup_schedules)
    ) THEN
        RAISE EXCEPTION 'Selected calendar is referenced outside selected tenants';
    END IF;
END $cleanup$;
"""

    @staticmethod
    def filters():
        return [
            ("execution_dependencies", "execution_id IN (SELECT id FROM cleanup_executions)"),
            ("deadline_alerts", "id IN (SELECT id FROM cleanup_executions)"),
            ("execution_attempts", "execution_id IN (SELECT id FROM cleanup_executions)"),
            ("event_outbox", "id IN (SELECT id FROM cleanup_executions)"),
            ("executions", "id IN (SELECT id FROM cleanup_executions)"),
            ("misfire_audit", "schedule_id IN (SELECT id FROM cleanup_schedules)"),
            ("fires", "schedule_id IN (SELECT id FROM cleanup_schedules)"),
            ("event_receipts", "tenant_id IN (SELECT id FROM cleanup_tenants)"),
            ("schedule_calendar_members", "schedule_id IN (SELECT id FROM cleanup_schedules)"),
            ("job_dependencies", "schedule_id IN (SELECT id FROM cleanup_schedules)"),
            ("jobs", "schedule_id IN (SELECT id FROM cleanup_schedules)"),
            ("schedules", "id IN (SELECT id FROM cleanup_schedules)"),
            ("calendar_dates", "calendar_id IN (SELECT id FROM cleanup_calendars)"),
            ("business_calendars", "id IN (SELECT id FROM cleanup_calendars)"),
            ("executors", "EXISTS (SELECT 1 FROM cleanup_tenants t WHERE starts_with(queue_name,'kalachakra.'||t.id||'.'))"),
            ("execution_groups", "tenant_id IN (SELECT id FROM cleanup_tenants)"),
            ("tenants", "id IN (SELECT id FROM cleanup_tenants)"),
        ]

    def plan(self, ids):
        counts = "\n".join(f"SELECT '{table}', count(*) FROM {table} WHERE {where};"
                           for table, where in self.filters())
        return self.sql("BEGIN;\nSET LOCAL lock_timeout='5s';\n" +
                        self.scope_sql(ids) + counts + "\nROLLBACK;")

    def delete_db(self, ids):
        queries = "\n".join(f"DELETE FROM {table} WHERE {where};"
                            for table, where in self.filters())
        return self.sql("BEGIN;\nSET LOCAL lock_timeout='5s';\n" +
                        self.scope_sql(ids) + queries + "\nCOMMIT;")

    def run(self):
        ids, queues, exchanges = self.inventory()
        print(f"PostgreSQL: 127.0.0.1:{self.a.db_port}/{self.a.db}, schema={self.a.schema}")
        print(f"RabbitMQ: 127.0.0.1:{self.a.rabbit_port}, vhost={self.a.vhost!r}")
        if not ids:
            print("No generated load-test tenants found. Nothing to clean.")
            return
        print("\nSelected tenants:")
        for t in ids:
            print(" ", t)
        print("\nDatabase rows in scope (table|count):")
        print(self.plan(ids))
        print("\nRabbitMQ queues in scope:")
        for q in queues:
            print(f"  {q['name']}  ready={q.get('messages_ready', '?')} "
                  f"unacked={q.get('messages_unacknowledged', '?')} consumers={q.get('consumers', '?')}")
        print(f"Queues: {len(queues)}; messages: {sum(int(q.get('messages', 0) or 0) for q in queues)}")
        print("Tenant dispatch exchanges:", ", ".join(exchanges) or "(none)")
        if not self.a.apply:
            print("\nDRY RUN — nothing deleted. Repeat with --apply after reviewing the scope.")
            return
        if any(q.get("consumers") != 0 or q.get("messages_unacknowledged") != 0 for q in queues):
            raise RuntimeError("A selected queue is in use or its counters are unavailable. Stop executors and retry.")
        print("\nThis will permanently discard the selected test messages and records.")
        print("Stop every Kalachakra application/publisher/scheduler and executor first.")
        if input("Type CLEAN LOADTESTS to confirm: ").strip() != "CLEAN LOADTESTS":
            print("Cancelled. Nothing deleted.")
            return
        # Recheck scope and consumer state just before destructive operations.
        ids2, queues2, exchanges2 = self.inventory()
        if ids != ids2 or {q["name"] for q in queues} != {q["name"] for q in queues2} or exchanges != exchanges2:
            raise RuntimeError("Cleanup scope changed; rerun the dry run.")
        if any(q.get("consumers") != 0 or q.get("messages_unacknowledged") != 0 for q in queues2):
            raise RuntimeError("A consumer is active or queue metrics are unavailable.")
        self.plan(ids)  # Check the database scope again before deleting broker objects.
        try:
            for q in queues2:
                name = urllib.parse.quote(q["name"], safe="")
                self.rabbit(f"/queues/{self.vhost}/{name}?if-unused=true", "DELETE")
            for x in exchanges2:
                name = urllib.parse.quote(x, safe="")
                self.rabbit(f"/exchanges/{self.vhost}/{name}?if-unused=true", "DELETE")
            self.delete_db(ids)
        except Exception:
            print("Cleanup may be partial: RabbitMQ and PostgreSQL cannot share an atomic transaction. "
                  "Keep applications stopped, correct the failure and rerun the same scope.", file=sys.stderr)
            raise
        remaining = self.plan(ids)
        final_ids, final_q, final_x = self.inventory()
        print("\nRemaining database rows (table|count):\n" + remaining)
        print(f"Remaining selected queues: {len(final_q)}; exchanges: {len(final_x)}")
        if any(int(line.split("|")[-1]) != 0 for line in remaining.splitlines()) or final_q or final_x:
            raise RuntimeError("Cleanup verification found remaining data. Keep applications stopped and inspect.")
        print("\nCleanup completed. Unrelated tenants, tables and queues were preserved.")

def main():
    try:
        Cleanup(parse_args()).run()
    except (RuntimeError, OSError, ValueError, EOFError, KeyboardInterrupt) as exc:
        print(f"Cleanup stopped: {exc}", file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    sys.exit(main())
