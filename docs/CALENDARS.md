# Business calendar management (0.23.0)

A calendar revision is immutable, tenant-scoped, and stored in the shared database.
Jobs reference a specific revision, so uploading a new revision never silently changes
existing schedules. Effective dates are inclusive and evaluated in each job's timezone.
An expired calendar makes its recurring schedule dormant; assigning a suitable revision
recalculates its next occurrence. Already created executions are not changed.

## Business-user workflow

1. Download the tenant-specific Excel template.
2. Fill the two worksheets and upload.
3. Preview the calendar for a year.
4. Compare the effect of a candidate revision on the schedules using the current revision.
5. Explicitly assign the new revision to the relevant jobs.
6. Monitor expiry, create the next revision and repeat.

### Excel (.xlsx)

**Calendar Definition**: Property / Value columns. Keep the property labels unchanged.

| Property | Example |
|---|---|
| Calendar ID | india |
| Calendar Name | India business calendar |
| Tenant | finance |
| Version | 1 |
| Effective From | 2027-01-01 |
| Effective To | 2027-12-31 |
| Working Days | MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY |
| Fiscal Year Start | 4 |

**Calendar Exceptions**: Date / Day Type / Description columns.

| Date | Day Type | Description |
|---|---|---|
| 2027-01-26 | NON_WORKING | Republic Day |
| 2027-01-30 | WORKING | Special working Saturday |

Sample only, not an authoritative holiday list. Working overrides supersede
the default weekdays. Date cells may be ISO text or Excel dates. Formulas are
not evaluated and are rejected in input fields. Day Type offers a dropdown.
Blank effective dates are supported for indefinite calendars; use finite dates
for annually maintained holiday lists. The maximum input is 2 MiB and 10,000
exceptions. Duplicate/conflicting dates, exceptions outside validity, unknown
properties, invalid weekdays, reversed date ranges and tenant mismatches are
rejected before persistence. Duplicate revision creation is HTTP 409.

### REST examples

Set BASE=http://127.0.0.1:8080/api/tenants/finance after creating the tenant.

```sh
curl -f "$BASE/calendars/template.xlsx" -o calendar.xlsx
# Edit calendar.xlsx first
curl -f -X POST "$BASE/calendars/import/xlsx" -F file=@calendar.xlsx
curl -f "$BASE/calendars/india-v1/xlsx" -o india-v1.xlsx
curl -f "$BASE/calendars/india-v1/csv" -o india-v1.csv
curl -f "$BASE/calendars/india-v1/preview?year=2027"
curl -f "$BASE/calendars"
curl -f "$BASE/calendars/expiry?withinDays=30"
```

JSON is the canonical API input for automation. POST /calendars/versions:

```json
{
  "id":"india",
  "version":2,
  "name":"India 2027",
  "effectiveFrom":"2027-01-01",
  "effectiveTo":"2027-12-31",
  "workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
  "fiscalYearStartMonth":4,
  "exceptions":[
    {"date":"2027-01-26","type":"NON_WORKING","description":"Republic Day"}
  ]
}
```

CSV is the same exception table (UTF-8, RFC 4180 quoting, header required):
```csv
Date,Day Type,Description
2027-01-26,NON_WORKING,Republic Day
2027-01-30,WORKING,Special working Saturday
```
For CSV import, put the JSON definition above in definition.json with an empty
exceptions array; the multipart CSV file supplies the exceptions.
```sh
curl -f -X POST "$BASE/calendars/import/csv" \
  -F 'definition=@definition.json;type=application/json' -F file=@exceptions.csv
curl -f "$BASE/calendars/india-v1/impact?candidate=india-v2"
curl -f -X PUT "$BASE/jobs/report/calendar" \
  -H 'Content-Type: application/json' -d '{"id":"india-v2","rule":"BUSINESS_DAY"}'
```

CSV exports prefix potentially formula-like descriptions with an apostrophe for
spreadsheet safety; use XLSX for exact description round-trips. JSON and XLSX
exports preserve descriptions as literal data. Importing an exported revision
again requires incrementing its version. The legacy calendar POST and keys
remain supported; legacy records are represented as revision 1 with no validity
bounds.

## Scheduling and operations

- BUSINESS_DAY, FIRST_BUSINESS_DAY, LAST_BUSINESS_DAY, LAST_FISCAL_QUARTER_DAY
  filter candidate dates. First/last rules do not infer unknown dates outside
  coverage; use a daily cron for these period-based rules.
- PRECEDING_BUSINESS_DAY and FOLLOWING_BUSINESS_DAY adjust cron occurrences to
  the nearest eligible day in that direction, at the same local time. These
  require a single numeric hour and minute and a CRON trigger. Search is bounded
  to 31 days per adjustment and never shifts outside the revision's coverage.
  Multiple original occurrences resolving to the same instant produce one fire.
  DST gaps are skipped; ambiguous local times use the earlier offset.
  Execution windows remain applicable.
- Preview lists every day of the requested year and distinguishes holidays,
  working overrides, weekdays, weekends and outside-validity dates.
- Impact is a read-only estimate from the current database clock, not a
  transactionally locked forecast or bulk migration. It reports affected
  assignments and their projected next fire under the candidate revision.
  Missed older occurrences are not forecast by this endpoint.
- Expiry lists past and approaching effective end dates, including assignment
  counts. The Actuator metric kalachakra.calendars.expiring.assigned counts
  assigned expiring/expired calendar revisions within 30 days (UTC date).
  Configure an external monitoring alert on the gauge; no email or notification
  integration is provided.
- Revision selection is explicit, not automatically switched by effective date.
  No automatic holiday feed, UI, approval workflow, or bulk reassignment.

## Database setup

Use the fresh Kalachakra Dispatch schema; see README.md. Existing Native Cron
databases must not be upgraded in place with these scripts.

For composition of multiple calendar revisions on one schedule, see
[COMPOSITION-AND-FORECAST.md](COMPOSITION-AND-FORECAST.md).
