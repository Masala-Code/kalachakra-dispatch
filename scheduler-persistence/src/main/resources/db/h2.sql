-- Kalachakra Dispatch complete H2 schema. Safe to initialize repeatedly.

CREATE TABLE IF NOT EXISTS tenants (
  id VARCHAR(63) PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS event_receipts (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(63) NOT NULL REFERENCES tenants(id),
  event_id VARCHAR(63) NOT NULL,
  event_name VARCHAR(63) NOT NULL,
  source VARCHAR(63) NOT NULL,
  received_at BIGINT NOT NULL,
  matched_jobs INTEGER NOT NULL,
  triggered_jobs INTEGER NOT NULL,
  skipped_jobs INTEGER NOT NULL,
  UNIQUE(tenant_id,event_id)
);
CREATE INDEX IF NOT EXISTS event_receipts_history ON event_receipts(tenant_id,received_at);
CREATE TABLE IF NOT EXISTS schedules (
  id VARCHAR(128) PRIMARY KEY,
  cron VARCHAR(256),
  zone_id VARCHAR(128) NOT NULL,
  policy VARCHAR(16) NOT NULL,
  catch_up_limit INTEGER NOT NULL,
  paused INTEGER NOT NULL,
  next_fire BIGINT NOT NULL,
  version BIGINT NOT NULL,
  calendar_id VARCHAR(128),
  calendar_rule VARCHAR(32),
  settings VARCHAR(512),
  calendar_set_version BIGINT,
  event_name VARCHAR(63)
);
CREATE INDEX IF NOT EXISTS schedules_due ON schedules(paused,next_fire);
CREATE INDEX IF NOT EXISTS schedules_event_name ON schedules(event_name);
CREATE TABLE IF NOT EXISTS fires (
  id VARCHAR(64) PRIMARY KEY,
  schedule_id VARCHAR(128) NOT NULL REFERENCES schedules(id),
  scheduled_at BIGINT NOT NULL,
  recorded_at BIGINT NOT NULL,
  kind VARCHAR(16) NOT NULL,
  event_receipt_id VARCHAR(64) REFERENCES event_receipts(id)
);
CREATE INDEX IF NOT EXISTS fires_schedule ON fires(schedule_id,scheduled_at);
CREATE INDEX IF NOT EXISTS fires_event_receipt ON fires(event_receipt_id);
CREATE TABLE IF NOT EXISTS execution_groups (
  tenant_id VARCHAR(63) NOT NULL,
  group_id VARCHAR(63) NOT NULL,
  queue_name VARCHAR(150) NOT NULL UNIQUE,
  PRIMARY KEY(tenant_id,group_id),
  FOREIGN KEY(tenant_id) REFERENCES tenants(id)
);
CREATE TABLE IF NOT EXISTS jobs (
  schedule_id VARCHAR(128) PRIMARY KEY,
  tenant_id VARCHAR(63) NOT NULL,
  job_id VARCHAR(63) NOT NULL,
  group_id VARCHAR(63),
  dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR(2000),
  http_method VARCHAR(8),
  http_timeout_seconds INTEGER,
  http_auth_ref VARCHAR(63),
  http_idempotent INTEGER,
  http_callback_seconds INTEGER,
  dependency_wait_seconds INTEGER,
  deadline_reference VARCHAR(24),
  deadline_interval_seconds INTEGER,
  alert_type VARCHAR(8),
  alert_destination VARCHAR(2000),
  alert_auth_ref VARCHAR(63),
  handler VARCHAR(80) NOT NULL,
  payload VARCHAR(2000) NOT NULL,
  max_attempts INTEGER NOT NULL,
  UNIQUE(tenant_id,job_id),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id),
  FOREIGN KEY(tenant_id) REFERENCES tenants(id),
  FOREIGN KEY(tenant_id,group_id) REFERENCES execution_groups(tenant_id,group_id)
);
CREATE TABLE IF NOT EXISTS executions (
  id VARCHAR(64) PRIMARY KEY,
  schedule_id VARCHAR(128) NOT NULL,
  queue_name VARCHAR(150) NOT NULL,
  dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR(2000),
  http_method VARCHAR(8),
  http_timeout_seconds INTEGER,
  http_auth_ref VARCHAR(63),
  http_idempotent INTEGER,
  http_callback_seconds INTEGER,
  dependency_wait_seconds INTEGER,
  dependency_timeout_at BIGINT,
  dependency_check_at BIGINT,
  deadline_reference VARCHAR(24),
  deadline_interval_seconds INTEGER,
  alert_type VARCHAR(8),
  alert_destination VARCHAR(2000),
  alert_auth_ref VARCHAR(63),
  deadline_at BIGINT,
  deadline_status VARCHAR(20) DEFAULT 'DISABLED' NOT NULL,
  completed_at BIGINT,
  handler VARCHAR(80) NOT NULL,
  payload VARCHAR(2000) NOT NULL,
  max_attempts INTEGER NOT NULL,
  status VARCHAR(20) NOT NULL,
  attempts INTEGER NOT NULL,
  claim_token VARCHAR(64),
  lease_until BIGINT NOT NULL,
  result VARCHAR(2000),
  updated_at BIGINT NOT NULL,
  FOREIGN KEY(id) REFERENCES fires(id)
);
CREATE INDEX IF NOT EXISTS executions_schedule ON executions(schedule_id,updated_at);
CREATE INDEX IF NOT EXISTS executions_http_due ON executions(dispatch_type,status,lease_until);
CREATE TABLE IF NOT EXISTS event_outbox (
  id VARCHAR(64) PRIMARY KEY,
  queue_name VARCHAR(150) NOT NULL,
  dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL,
  state VARCHAR(16) NOT NULL,
  claim_token VARCHAR(64),
  available_at BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  attempts INTEGER NOT NULL,
  FOREIGN KEY(id) REFERENCES executions(id)
);
CREATE INDEX IF NOT EXISTS outbox_due ON event_outbox(dispatch_type,state,available_at,lease_until);
CREATE TABLE IF NOT EXISTS executors (
  id VARCHAR(64) PRIMARY KEY,
  queue_name VARCHAR(150) NOT NULL,
  last_seen BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS business_calendars (
  id VARCHAR(128) PRIMARY KEY,
  fiscal_start INTEGER NOT NULL,
  weekday_mask INTEGER NOT NULL,
  logical_id VARCHAR(128),
  revision_no INTEGER DEFAULT 1 NOT NULL,
  display_name VARCHAR(160),
  valid_from VARCHAR(10),
  valid_to VARCHAR(10)
);
CREATE TABLE IF NOT EXISTS calendar_dates (
  calendar_id VARCHAR(128) NOT NULL,
  date_text VARCHAR(10) NOT NULL,
  is_workday INTEGER NOT NULL,
  description VARCHAR(500),
  PRIMARY KEY(calendar_id,date_text),
  FOREIGN KEY(calendar_id) REFERENCES business_calendars(id)
);

CREATE TABLE IF NOT EXISTS misfire_audit (
  id VARCHAR(64) PRIMARY KEY,
  schedule_id VARCHAR(128) NOT NULL,
  from_time BIGINT NOT NULL,
  through_time BIGINT NOT NULL,
  observed_at BIGINT NOT NULL,
  action VARCHAR(32) NOT NULL,
  fire_id VARCHAR(64),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id)
);
CREATE INDEX IF NOT EXISTS misfire_audit_schedule ON misfire_audit(schedule_id,observed_at);

CREATE UNIQUE INDEX IF NOT EXISTS calendar_revision_uk ON business_calendars(logical_id,revision_no);
CREATE INDEX IF NOT EXISTS schedule_calendar_ix ON schedules(calendar_id);
CREATE TABLE IF NOT EXISTS schedule_calendar_members (
  schedule_id VARCHAR(128) NOT NULL,
  set_version BIGINT NOT NULL,
  calendar_id VARCHAR(128) NOT NULL,
  member_type VARCHAR(8) NOT NULL,
  combine_mode VARCHAR(3) NOT NULL,
  PRIMARY KEY(schedule_id,set_version,calendar_id),
  FOREIGN KEY(schedule_id) REFERENCES schedules(id),
  FOREIGN KEY(calendar_id) REFERENCES business_calendars(id),
  CHECK (member_type IN ('INCLUDE','EXCLUDE')),
  CHECK (combine_mode IN ('AND','OR'))
);
CREATE INDEX IF NOT EXISTS calendar_member_ix ON schedule_calendar_members(calendar_id,schedule_id,set_version);

CREATE TABLE IF NOT EXISTS execution_attempts (
  execution_id VARCHAR(64) NOT NULL,
  attempt_no INTEGER NOT NULL,
  claim_token VARCHAR(64) NOT NULL UNIQUE,
  status VARCHAR(20) NOT NULL,
  started_at BIGINT NOT NULL,
  finished_at BIGINT,
  result VARCHAR(2000),
  PRIMARY KEY(execution_id,attempt_no),
  FOREIGN KEY(execution_id) REFERENCES executions(id)
);

CREATE INDEX IF NOT EXISTS exec_deadline_due ON executions(deadline_status,deadline_at);
CREATE TABLE IF NOT EXISTS deadline_alerts (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(63) NOT NULL,
  job_id VARCHAR(63) NOT NULL,
  deadline_at BIGINT NOT NULL,
  detected_at BIGINT NOT NULL,
  execution_status VARCHAR(20) NOT NULL,
  alert_type VARCHAR(8) NOT NULL,
  alert_destination VARCHAR(2000) NOT NULL,
  alert_auth_ref VARCHAR(63),
  delivery_status VARCHAR(16) NOT NULL,
  attempts INTEGER NOT NULL,
  available_at BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  claim_token VARCHAR(64),
  last_error VARCHAR(80),
  delivered_at BIGINT,
  FOREIGN KEY(id) REFERENCES executions(id)
);
CREATE INDEX IF NOT EXISTS deadline_alert_due ON deadline_alerts(delivery_status,available_at,lease_until);
CREATE INDEX IF NOT EXISTS deadline_alert_tenant ON deadline_alerts(tenant_id,job_id,detected_at);

CREATE TABLE IF NOT EXISTS job_dependencies (
  schedule_id VARCHAR(128) NOT NULL,
  prerequisite_id VARCHAR(128) NOT NULL,
  PRIMARY KEY(schedule_id,prerequisite_id),
  FOREIGN KEY(schedule_id) REFERENCES jobs(schedule_id),
  FOREIGN KEY(prerequisite_id) REFERENCES jobs(schedule_id),
  CHECK (schedule_id<>prerequisite_id)
);
CREATE TABLE IF NOT EXISTS execution_dependencies (
  execution_id VARCHAR(64) NOT NULL,
  prerequisite_id VARCHAR(128) NOT NULL,
  match_from BIGINT NOT NULL,
  match_until BIGINT NOT NULL,
  matched_execution_id VARCHAR(64),
  PRIMARY KEY(execution_id,prerequisite_id),
  FOREIGN KEY(execution_id) REFERENCES executions(id),
  FOREIGN KEY(prerequisite_id) REFERENCES jobs(schedule_id),
  FOREIGN KEY(matched_execution_id) REFERENCES executions(id),
  CHECK (match_from<match_until)
);
CREATE INDEX IF NOT EXISTS exec_dep_due ON executions(status,dependency_check_at,id);
