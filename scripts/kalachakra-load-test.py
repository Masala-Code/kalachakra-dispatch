#!/usr/bin/env python3
"""Register synchronized UNIX-cron jobs via the management API in a test environment."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone
import json
import sys
import time
import urllib.request
import urllib.error

UTC = timezone.utc


def parse_args():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--base-url", default="http://127.0.0.1:8080")
    p.add_argument("--jobs", type=int, default=1000)
    p.add_argument("--groups", type=int, default=1)
    p.add_argument("--workers", type=int, default=8)
    p.add_argument("--lead-minutes", type=int, default=5)
    a = p.parse_args()
    if not 1 <= a.groups <= a.jobs or not 1 <= a.workers <= 64:
        p.error("Require 1 <= groups <= jobs and 1 <= workers <= 64")
    if not 1 <= a.lead_minutes <= 1440:
        p.error("Lead time must be between 1 and 1440 minutes")
    return a


def run(a):
    now = datetime.now(UTC)
    tenant = "loadtest-" + now.strftime("%Y%m%d%H%M%S%f")
    target = (now + timedelta(minutes=a.lead_minutes)).replace(second=0, microsecond=0)
    cron = f"{target.minute} {target.hour} {target.day} {target.month} *"
    base = a.base_url.rstrip("/")
    route = f"/api/tenants/{tenant}"
    print(f"Tenant: {tenant}\nTarget UTC: {target.isoformat()}\nCron: {cron}", flush=True)
    print(f"Registering {a.jobs} jobs across {a.groups} groups; workers={a.workers}", flush=True)
    started = time.monotonic()

    def post(path, data):
        if datetime.now(UTC) >= target:
            raise RuntimeError("Registration reached the target minute; use a longer lead time")
        req = urllib.request.Request(base + path, data=json.dumps(data).encode(),
                                     headers={"Content-Type": "application/json"}, method="POST")
        try:
            # Never retry a POST automatically: the original may already have committed.
            with urllib.request.urlopen(req, timeout=30) as response:
                if response.status != 201:
                    raise RuntimeError(f"Expected HTTP 201, got {response.status}")
                return json.load(response)
        except urllib.error.HTTPError as exc:
            raise RuntimeError(f"HTTP {exc.code} from {path}: {exc.read(400).decode(errors='replace')}") from exc

    def group(i):
        return f"group-{i + 1:04d}"

    def create_job(i):
        job = f"job-{i + 1:06d}"
        result = post(route + "/jobs", {
            "id": job, "groupId": group(i % a.groups), "handler": "noop",
            "payload": "{}", "maxAttempts": 1, "cron": cron, "zone": "UTC",
            "policy": "FIRE_ONCE", "catchUpLimit": 1
        })
        actual = datetime.fromisoformat(result["nextFire"].replace("Z", "+00:00"))
        if actual != target:
            raise RuntimeError(f"{job}: expected {target.isoformat()}, got {actual.isoformat()}")

    post("/api/tenants", {"id": tenant})
    for i in range(a.groups):
        post(route + "/groups", {"id": group(i)})

    with ThreadPoolExecutor(max_workers=a.workers) as pool:
        futures = [pool.submit(create_job, i) for i in range(a.jobs)]
        try:
            for done, future in enumerate(as_completed(futures), 1):
                future.result()
                if done % 1000 == 0 or done == a.jobs:
                    print(f"Registered {done}/{a.jobs}", flush=True)
        except BaseException:
            for future in futures:
                future.cancel()
            raise
    if datetime.now(UTC) >= target:
        raise RuntimeError("Registration did not finish before the trigger minute")
    print(f"Registration completed in {time.monotonic() - started:.2f} seconds.")
    print(f"Verify tenant {tenant} in PostgreSQL and RabbitMQ after {target.isoformat()}.")
    print("The cron recurs annually; clean up after collecting results.")


if __name__ == "__main__":
    try:
        run(parse_args())
    except (OSError, RuntimeError, ValueError, KeyError, TypeError, KeyboardInterrupt) as exc:
        print(f"Load test stopped: {exc}. Partial data may exist; clean the printed tenant before retrying.",
              file=sys.stderr)
        sys.exit(1)
