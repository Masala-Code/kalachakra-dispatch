-- Apply once after the deadline migration; stop scheduler instances before upgrade.
ALTER TABLE jobs ADD COLUMN dependency_wait_seconds INTEGER;
ALTER TABLE executions ADD COLUMN dependency_wait_seconds INTEGER;
ALTER TABLE executions ADD COLUMN dependency_timeout_at BIGINT;
ALTER TABLE executions ADD COLUMN dependency_check_at BIGINT;
CREATE TABLE job_dependencies (
  schedule_id VARCHAR(128) NOT NULL,
  prerequisite_id VARCHAR(128) NOT NULL,
  PRIMARY KEY(schedule_id,prerequisite_id),
  FOREIGN KEY(schedule_id) REFERENCES jobs(schedule_id),
  FOREIGN KEY(prerequisite_id) REFERENCES jobs(schedule_id),
  CHECK (schedule_id<>prerequisite_id)
);
CREATE TABLE execution_dependencies (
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
CREATE INDEX exec_dep_due ON executions(status,dependency_check_at,id);
