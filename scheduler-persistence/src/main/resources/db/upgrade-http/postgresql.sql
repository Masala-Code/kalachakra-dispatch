-- OPTIONAL one-time upgrade from the original v0.22.0 MQ-only schema.
-- Stop all application instances/consumers, back up first; do not use on a fresh schema.
BEGIN;
ALTER TABLE jobs ALTER COLUMN group_id DROP NOT NULL;
ALTER TABLE jobs ADD COLUMN dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL;
ALTER TABLE jobs ADD COLUMN http_url VARCHAR(2000);
ALTER TABLE jobs ADD COLUMN http_method VARCHAR(8);
ALTER TABLE jobs ADD COLUMN http_timeout_seconds INTEGER;
ALTER TABLE jobs ADD COLUMN http_auth_ref VARCHAR(63);
ALTER TABLE jobs ADD COLUMN http_idempotent INTEGER;
ALTER TABLE jobs ADD COLUMN http_callback_seconds INTEGER;
ALTER TABLE executions ADD COLUMN dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL;
ALTER TABLE executions ADD COLUMN http_url VARCHAR(2000);
ALTER TABLE executions ADD COLUMN http_method VARCHAR(8);
ALTER TABLE executions ADD COLUMN http_timeout_seconds INTEGER;
ALTER TABLE executions ADD COLUMN http_auth_ref VARCHAR(63);
ALTER TABLE executions ADD COLUMN http_idempotent INTEGER;
ALTER TABLE executions ADD COLUMN http_callback_seconds INTEGER;
ALTER TABLE event_outbox ADD COLUMN dispatch_type VARCHAR(8) DEFAULT 'MQ' NOT NULL;
ALTER TABLE jobs ADD CONSTRAINT jobs_tenant_fk FOREIGN KEY (tenant_id) REFERENCES tenants(id);
CREATE INDEX executions_http_due ON executions(dispatch_type,status,lease_until);
DROP INDEX outbox_due;
CREATE INDEX outbox_due ON event_outbox(dispatch_type,state,available_at,lease_until);
COMMIT;
