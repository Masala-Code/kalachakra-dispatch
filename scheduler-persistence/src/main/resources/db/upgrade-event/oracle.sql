-- One-time upgrade from the HTTP-enabled schema. Stop all instances and take a backup.
ALTER TABLE schedules MODIFY (cron NULL);
ALTER TABLE schedules ADD event_name VARCHAR2(63);
CREATE INDEX schedules_event_name ON schedules(event_name);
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
ALTER TABLE fires ADD event_receipt_id VARCHAR2(64);
ALTER TABLE fires ADD CONSTRAINT fires_event_receipt_fk FOREIGN KEY(event_receipt_id) REFERENCES event_receipts(id);
CREATE INDEX fires_event_receipt ON fires(event_receipt_id);
