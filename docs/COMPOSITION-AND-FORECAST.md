# Kalachakra Dispatch — Composite calendars and future scheduling forecast

The job-to-schedule relationship remains strictly one-to-one. No additional
triggers have been introduced. A job can optionally reference a single calendar
as before, or a set of immutable calendar revisions.

## 1. Associating calendars

Create or upload the independent calendar revisions using CALENDARS.md.
The existing single calendar endpoint still works. Use the new endpoint to
replace a job's entire assignment with a composed set:

```sh
BASE=http://127.0.0.1:8080/api/tenants/finance
curl -X PUT "$BASE/jobs/settlement/calendars" \
  -H 'Content-Type: application/json' -d '{
    "mode":"AND",
    "include":["india-v1","uk-v1"],
    "exclude":["maintenance-v1"],
    "rule":"BUSINESS_DAY"
  }'
```

- AND: every included revision must cover the date and consider it working.
- OR: at least one included revision must cover the date and consider it working.
- EXCLUDE: each listed blackout calendar must cover the date; its explicit
  NON_WORKING exception dates veto execution. Default weekend patterns do not
  exclude dates by themselves in an exclusion calendar. This lets a maintenance
  calendar contain only blackout exceptions.
- Effective dates remain inclusive and are evaluated in the job's time zone.
  Outside required coverage means ineligible; OR may continue with any
  covered member. A blackout calendar outside validity fails closed.
- All existing calendar rules act on the combined set of working days, e.g.
  LAST_BUSINESS_DAY is the last effective business day, not the intersection
  of the individually calculated month ends. Fiscal-quarter rules require
  matching fiscal starting months among included calendars.
- Preceding/following adjustment uses combined coverage and combined day
  eligibility; the original single-hour/minute cron and 31-day constraints
  still apply. Windows remain applicable.
- No implicit revision switching. Membership is limited to 32 distinct
  revision references across include/exclude; at least one include is required.
  Nested Boolean expressions are not supported. AND/OR and EXCLUDE can be
  combined as shown.
- PUT the single-calendar endpoint to replace the set with one revision, or
  PUT an empty JSON object to the composed endpoint to clear the assignment.
- Manual triggering continues to bypass calendars by design.
- If a combination has no candidate within the existing bounded search
  horizon (up to 10 years), it becomes dormant. Assign another calendar or
  update the trigger to recalculate. An expired coverage period cannot
  generate out-of-coverage fires.
- Assignment updates retain the existing optimistic-locking protection.
  Existing fires/outbox records are not modified by a reassignment.

## 2. Database model

New column: SCHEDULES.calendar_set_version (nullable BIGINT/NUMBER(19)).
Legacy single-calendar assignments remain in SCHEDULES.calendar_id.

New table SCHEDULE_CALENDAR_MEMBERS:

| Column | Type | Constraint |
|---|---|---|
| schedule_id | VARCHAR(128) | PK part, FK SCHEDULES |
| set_version | BIGINT | PK part |
| calendar_id | VARCHAR(128) | PK part, FK BUSINESS_CALENDARS |
| member_type | VARCHAR(8) | INCLUDE or EXCLUDE |
| combine_mode | VARCHAR(3) | AND or OR |

All rows of a set are inserted in the same transaction as advancing the
schedule version/pointer. Sets are immutable and the pointer identifies the
active set. Old member rows are retained, so even a reader that saw an older
schedule version can reconstruct its membership without mixing new members
into the old version. No rows are copied on routine schedule advancement.
The separate schedule rule is current configuration, not a complete historical
change audit. Only active assignments count toward expiry and impact.
The existing calendar impact route substitutes the requested candidate
revision for that member, retaining the other active members.

Fresh database scripts include the table and column. Use a fresh schema for
Kalachakra Dispatch; see README.md. Oracle/PostgreSQL live validation remains
required.

## 3. Forecast APIs

A forecast enumerates expected recurring scheduled instants, not committed
execution records. It uses the same rule processing as the live scheduler:
UNIX cron, time zone / DST, calendar composition, fixed-rate, one-time,
and execution windows. Forecast does **not** create fires, execution/outbox
records, audits, acquire locks, or modify schedule state. EVENT schedules have no predictable instant and return a WAITING_FOR_EVENT note (or PAUSED when paused). Calendar eligibility for an event is evaluated on the actual receipt date in the job zone.

Single job:
```sh
curl "$BASE/jobs/settlement/forecast?from=2027-01-01T00:00:00Z&to=2027-01-08T00:00:00Z&limit=1000"
```

Tenant-wide:
```sh
curl "$BASE/forecast?from=2027-01-01T00:00:00Z&to=2027-01-08T00:00:00Z&limit=1000"
```

Inputs: ISO-8601 UTC/offset instants, inclusive from, exclusive to. Omit from
to start at the database clock. A past from is clamped to the database clock.
End must be future; range <=366 days; 1..10,000 events per response (default
1,000); tenant forecast <=1,000 jobs (above this use per-job queries).
Results are ordered chronologically, then by schedule ID. Each row includes
the schedule version, instant, local wall time and time zone. UTC-hour bucket
counts summarize returned occurrences only. If the event limit truncates
results, truncated=true. No full-workload extrapolation from truncated results.

Exceptions to deterministic forecasts:
- Paused schedules are omitted and noted.
- Consumed/dormant schedules are omitted and noted.
- Fixed-delay schedules expose only the already-known next occurrence.
  If awaiting a completion, no future time is predicted.
- Misfire recovery, ad-hoc triggers, actual runtime duration, execution overlap,
  resource contention, worker availability and future configuration changes are
  not forecast. It is a read-only best-effort per-job configuration snapshot,
  not a tenant-wide transactionally consistent future guarantee.

No changes to job handler, execution groups, permissions or one-job/one-trigger
contract are necessary. REST responses include calendarComposition for the
new assignment; calendarId is null when a composition is used.
