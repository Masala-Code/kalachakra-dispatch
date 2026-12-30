-- OPTIONAL one-time upgrade from the original v0.22.0 MQ-only schema.
-- Stop all application instances/consumers, back up first; do not use on a fresh schema.
-- Oracle DDL commits implicitly; verify each statement and recover from backup on failure.
ALTER TABLE jobs MODIFY (group_id NULL);
ALTER TABLE jobs ADD (
  dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR2(2000),
  http_method VARCHAR2(8),
  http_timeout_seconds NUMBER(10),
  http_auth_ref VARCHAR2(63),
  http_idempotent NUMBER(10),
  http_callback_seconds NUMBER(10)
);
ALTER TABLE executions ADD (
  dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL,
  http_url VARCHAR2(2000),
  http_method VARCHAR2(8),
  http_timeout_seconds NUMBER(10),
  http_auth_ref VARCHAR2(63),
  http_idempotent NUMBER(10),
  http_callback_seconds NUMBER(10)
);
ALTER TABLE event_outbox ADD (dispatch_type VARCHAR2(8) DEFAULT 'MQ' NOT NULL);
ALTER TABLE jobs ADD CONSTRAINT jobs_tenant_fk FOREIGN KEY (tenant_id) REFERENCES tenants(id);
CREATE INDEX executions_http_due ON executions(dispatch_type,status,lease_until);
DROP INDEX outbox_due;
CREATE INDEX outbox_due ON event_outbox(dispatch_type,state,available_at,lease_until);
