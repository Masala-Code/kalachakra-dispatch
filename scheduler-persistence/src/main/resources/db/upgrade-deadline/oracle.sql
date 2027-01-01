-- Apply once after upgrade-event. Stop all server nodes and back up first.
ALTER TABLE jobs ADD deadline_reference VARCHAR2(24);
ALTER TABLE jobs ADD deadline_interval_seconds NUMBER(10);
ALTER TABLE jobs ADD alert_type VARCHAR2(8);
ALTER TABLE jobs ADD alert_destination VARCHAR2(2000);
ALTER TABLE jobs ADD alert_auth_ref VARCHAR2(63);
ALTER TABLE executions ADD deadline_reference VARCHAR2(24);
ALTER TABLE executions ADD deadline_interval_seconds NUMBER(10);
ALTER TABLE executions ADD alert_type VARCHAR2(8);
ALTER TABLE executions ADD alert_destination VARCHAR2(2000);
ALTER TABLE executions ADD alert_auth_ref VARCHAR2(63);
ALTER TABLE executions ADD deadline_at NUMBER(19);
ALTER TABLE executions ADD deadline_status VARCHAR2(20) DEFAULT 'DISABLED' NOT NULL;
ALTER TABLE executions ADD completed_at NUMBER(19);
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
