-- Apply once after upgrade-event. Stop all server nodes and back up first.
ALTER TABLE jobs ADD deadline_reference VARCHAR(24);
ALTER TABLE jobs ADD deadline_interval_seconds INTEGER;
ALTER TABLE jobs ADD alert_type VARCHAR(8);
ALTER TABLE jobs ADD alert_destination VARCHAR(2000);
ALTER TABLE jobs ADD alert_auth_ref VARCHAR(63);
ALTER TABLE executions ADD deadline_reference VARCHAR(24);
ALTER TABLE executions ADD deadline_interval_seconds INTEGER;
ALTER TABLE executions ADD alert_type VARCHAR(8);
ALTER TABLE executions ADD alert_destination VARCHAR(2000);
ALTER TABLE executions ADD alert_auth_ref VARCHAR(63);
ALTER TABLE executions ADD deadline_at BIGINT;
ALTER TABLE executions ADD deadline_status VARCHAR(20) DEFAULT 'DISABLED' NOT NULL;
ALTER TABLE executions ADD completed_at BIGINT;
CREATE INDEX exec_deadline_due ON executions(deadline_status,deadline_at);
CREATE TABLE deadline_alerts (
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
CREATE INDEX deadline_alert_due ON deadline_alerts(delivery_status,available_at,lease_until);
CREATE INDEX deadline_alert_tenant ON deadline_alerts(tenant_id,job_id,detected_at);
