-- One-time upgrade from the HTTP-enabled schema. Stop all instances and take a backup.
BEGIN;
ALTER TABLE schedules ALTER COLUMN cron DROP NOT NULL;
ALTER TABLE schedules ADD event_name VARCHAR(63);
CREATE INDEX schedules_event_name ON schedules(event_name);
CREATE TABLE event_receipts (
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
CREATE INDEX event_receipts_history ON event_receipts(tenant_id,received_at);
ALTER TABLE fires ADD event_receipt_id VARCHAR(64);
ALTER TABLE fires ADD CONSTRAINT fires_event_receipt_fk FOREIGN KEY(event_receipt_id) REFERENCES event_receipts(id);
CREATE INDEX fires_event_receipt ON fires(event_receipt_id);
COMMIT;
