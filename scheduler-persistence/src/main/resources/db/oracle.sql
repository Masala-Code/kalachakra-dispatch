-- Kalachakra Dispatch fresh installation schema — oracle
-- Run once against an empty dedicated schema. No migration or data updates.

CREATE TABLE tenants (
  id VARCHAR2(63) PRIMARY KEY
);
CREATE TABLE event_receipts (
  id VARCHAR2(64) PRIMARY KEY,
  tenant_id VARCHAR2(63) NOT NULL REFERENCES tenants(id),
  event_id VARCHAR2(63) NOT NULL,
  event_name VARCHAR2(63) NOT NULL,
  source VARCHAR2(63) NOT NULL,
  received_at NUMBER(19) NOT NULL,
  matched_jobs NUMBER(10) NOT NULL,
  triggered_jobs NUMBER(10) NOT NULL,
  skipped_jobs NUMBER(10) NOT NULL,
  UNIQUE(tenant_id,event_id)
);
CREATE INDEX event_receipts_history ON event_receipts(tenant_id,received_at);
CREATE TABLE schedules (
  id VARCHAR2(128) PRIMARY KEY,
  cron VARCHAR2(256),
  zone_id VARCHAR2(128) NOT NULL,
  policy VARCHAR2(16) NOT NULL,
  catch_up_limit NUMBER(10) NOT NULL,
  paused NUMBER(10) NOT NULL,
  next_fire NUMBER(19) NOT NULL,
  version NUMBER(19) NOT NULL,
  calendar_id VARCHAR2(128),
  calendar_rule VARCHAR2(32),
  settings VARCHAR2(512),
  calendar_set_version NUMBER(19),
  event_name VARCHAR2(63)
);
CREATE INDEX schedules_due ON schedules(paused,next_fire);
CREATE INDEX schedules_event_name ON schedules(event_name);
CREATE TABLE fires (
  id VARCHAR2(64) PRIMARY KEY,
  schedule_id VARCHAR2(128) NOT NULL REFERENCES schedules(id),
  scheduled_at NUMBER(19) NOT NULL,
  recorded_at NUMBER(19) NOT NULL,
  kind VARCHAR2(16) NOT NULL,
  event_receipt_id VARCHAR2(64) REFERENCES event_receipts(id)
);
CREATE INDEX fires_schedule ON fires(schedule_id,scheduled_at);
CREATE INDEX fires_event_receipt ON fires(event_receipt_id);
CREATE TABLE execution_groups (
  tenant_id VARCHAR2(63) NOT NULL,
  group_id VARCHAR2(63) NOT NULL,
  queue_name VARCHAR2(150) NOT NULL UNIQUE,
  PRIMARY KEY(tenant_id,group_id),
  FOREIGN KEY(tenant_id) REFERENCES tenants(id)
);
CREATE TABLE jobs (
  schedule_id VARCHAR2(128) PRIMARY KEY,
  tenant_id VARCHAR2(63) NOT NULL,
  job_id VARCHAR2(63) NOT NULL,
  group_id VARCHAR2(63),
  dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR2(2000),
  http_method VARCHAR2(8),
  http_timeout_seconds NUMBER(10),
  http_auth_ref VARCHAR2(63),
  http_idempotent NUMBER(10),
  http_callback_seconds NUMBER(10),
  dependency_wait_seconds NUMBER(10),
  deadline_reference VARCHAR2(24),
  deadline_interval_seconds NUMBER(10),
  alert_type VARCHAR2(8),
  alert_destination VARCHAR2(2000),
  alert_auth_ref VARCHAR2(63),
  handler VARCHAR2(80) NOT NULL,
  payload VARCHAR2(2000) NOT NULL,
  max_attempts NUMBER(10) NOT NULL,
  UNIQUE(tenant_id,job_id),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id),
  FOREIGN KEY(tenant_id) REFERENCES tenants(id),
  FOREIGN KEY(tenant_id,group_id) REFERENCES execution_groups(tenant_id,group_id)
);
CREATE TABLE executions (
  id VARCHAR2(64) PRIMARY KEY,
  schedule_id VARCHAR2(128) NOT NULL,
  queue_name VARCHAR2(150) NOT NULL,
  dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR2(2000),
  http_method VARCHAR2(8),
  http_timeout_seconds NUMBER(10),
  http_auth_ref VARCHAR2(63),
  http_idempotent NUMBER(10),
  http_callback_seconds NUMBER(10),
  dependency_wait_seconds NUMBER(10),
  dependency_timeout_at NUMBER(19),
  dependency_check_at NUMBER(19),
  deadline_reference VARCHAR2(24),
  deadline_interval_seconds NUMBER(10),
  alert_type VARCHAR2(8),
  alert_destination VARCHAR2(2000),
  alert_auth_ref VARCHAR2(63),
  deadline_at NUMBER(19),
  deadline_status VARCHAR2(20) DEFAULT 'DISABLED' NOT NULL,
  completed_at NUMBER(19),
  handler VARCHAR2(80) NOT NULL,
  payload VARCHAR2(2000) NOT NULL,
  max_attempts NUMBER(10) NOT NULL,
  status VARCHAR2(20) NOT NULL,
  attempts NUMBER(10) NOT NULL,
  claim_token VARCHAR2(64),
  lease_until NUMBER(19) NOT NULL,
  result VARCHAR2(2000),
  updated_at NUMBER(19) NOT NULL,
  FOREIGN KEY(id) REFERENCES fires(id)
);
CREATE INDEX executions_schedule ON executions(schedule_id,updated_at);
CREATE INDEX executions_http_due ON executions(dispatch_type,status,lease_until);
CREATE TABLE event_outbox (
  id VARCHAR2(64) PRIMARY KEY,
  queue_name VARCHAR2(150) NOT NULL,
  dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL,
  state VARCHAR2(16) NOT NULL,
  claim_token VARCHAR2(64),
  available_at NUMBER(19) NOT NULL,
  lease_until NUMBER(19) NOT NULL,
  attempts NUMBER(10) NOT NULL,
  FOREIGN KEY(id) REFERENCES executions(id)
);
CREATE INDEX outbox_due ON event_outbox(dispatch_type,state,available_at,lease_until);
CREATE TABLE executors (
  id VARCHAR2(64) PRIMARY KEY,
  queue_name VARCHAR2(150) NOT NULL,
  last_seen NUMBER(19) NOT NULL
);

CREATE TABLE business_calendars (
  id VARCHAR2(128) PRIMARY KEY,
  fiscal_start NUMBER(10) NOT NULL,
  weekday_mask NUMBER(10) NOT NULL,
  logical_id VARCHAR2(128),
  revision_no NUMBER(10) DEFAULT 1 NOT NULL,
  display_name VARCHAR2(160),
  valid_from VARCHAR2(10),
  valid_to VARCHAR2(10)
);
CREATE TABLE calendar_dates (
  calendar_id VARCHAR2(128) NOT NULL,
  date_text VARCHAR2(10) NOT NULL,
  is_workday NUMBER(10) NOT NULL,
  description VARCHAR2(500),
  PRIMARY KEY(calendar_id,date_text),
  FOREIGN KEY(calendar_id) REFERENCES business_calendars(id)
);

CREATE TABLE misfire_audit (
  id VARCHAR2(64) PRIMARY KEY,
  schedule_id VARCHAR2(128) NOT NULL,
  from_time NUMBER(19) NOT NULL,
  through_time NUMBER(19) NOT NULL,
  observed_at NUMBER(19) NOT NULL,
  action VARCHAR2(32) NOT NULL,
  fire_id VARCHAR2(64),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id)
);
CREATE INDEX misfire_audit_schedule ON misfire_audit(schedule_id,observed_at);

CREATE UNIQUE INDEX calendar_revision_uk ON business_calendars(logical_id,revision_no);
CREATE INDEX schedule_calendar_ix ON schedules(calendar_id);
CREATE TABLE schedule_calendar_members (
  schedule_id VARCHAR2(128) NOT NULL,
  set_version NUMBER(19) NOT NULL,
  calendar_id VARCHAR2(128) NOT NULL,
  member_type VARCHAR2(8) NOT NULL,
  combine_mode VARCHAR2(3) NOT NULL,
  PRIMARY KEY(schedule_id,set_version,calendar_id),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id),
  FOREIGN KEY(calendar_id) REFERENCES business_calendars(id),
  CHECK (member_type IN ('INCLUDE','EXCLUDE')),
  CHECK (combine_mode IN ('AND','OR'))
);
CREATE INDEX calendar_member_ix ON schedule_calendar_members(calendar_id,schedule_id,set_version);

CREATE TABLE execution_attempts (
  execution_id VARCHAR2(64) NOT NULL,
  attempt_no NUMBER(10) NOT NULL,
  claim_token VARCHAR2(64) NOT NULL UNIQUE,
  status VARCHAR2(20) NOT NULL,
  started_at NUMBER(19) NOT NULL,
  finished_at NUMBER(19),
  result VARCHAR2(2000),
  PRIMARY KEY(execution_id,attempt_no),
  FOREIGN KEY(execution_id) REFERENCES executions(id)
);

CREATE INDEX exec_deadline_due ON executions(deadline_status,deadline_at);
CREATE TABLE deadline_alerts (
  id VARCHAR2(64) PRIMARY KEY,
  tenant_id VARCHAR2(63) NOT NULL,
  job_id VARCHAR2(63) NOT NULL,
  deadline_at NUMBER(19) NOT NULL,
  detected_at NUMBER(19) NOT NULL,
  execution_status VARCHAR2(20) NOT NULL,
  alert_type VARCHAR2(8) NOT NULL,
  alert_destination VARCHAR2(2000) NOT NULL,
  alert_auth_ref VARCHAR2(63),
  delivery_status VARCHAR2(16) NOT NULL,
  attempts NUMBER(10) NOT NULL,
  available_at NUMBER(19) NOT NULL,
  lease_until NUMBER(19) NOT NULL,
  claim_token VARCHAR2(64),
  last_error VARCHAR2(80),
  delivered_at NUMBER(19),
  FOREIGN KEY(id) REFERENCES executions(id)
);
CREATE INDEX deadline_alert_due ON deadline_alerts(delivery_status,available_at,lease_until);
CREATE INDEX deadline_alert_tenant ON deadline_alerts(tenant_id,job_id,detected_at);

CREATE TABLE job_dependencies (
  schedule_id VARCHAR2(128) NOT NULL,
  prerequisite_id VARCHAR2(128) NOT NULL,
  PRIMARY KEY(schedule_id,prerequisite_id),
  FOREIGN KEY(schedule_id) REFERENCES jobs(schedule_id),
  FOREIGN KEY(prerequisite_id) REFERENCES jobs(schedule_id),
  CHECK (schedule_id<>prerequisite_id)
);
CREATE TABLE execution_dependencies (
  execution_id VARCHAR2(64) NOT NULL,
  prerequisite_id VARCHAR2(128) NOT NULL,
  match_from NUMBER(19) NOT NULL,
  match_until NUMBER(19) NOT NULL,
  matched_execution_id VARCHAR2(64),
  PRIMARY KEY(execution_id,prerequisite_id),
  FOREIGN KEY(execution_id) REFERENCES executions(id),
  FOREIGN KEY(prerequisite_id) REFERENCES jobs(schedule_id),
  FOREIGN KEY(matched_execution_id) REFERENCES executions(id),
  CHECK (match_from<match_until)
);
CREATE INDEX exec_dep_due ON executions(status,dependency_check_at,id);
