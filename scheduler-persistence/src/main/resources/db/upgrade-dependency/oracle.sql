-- Apply once after the deadline migration; stop scheduler instances before upgrade.
ALTER TABLE jobs ADD dependency_wait_seconds NUMBER(10);
ALTER TABLE executions ADD dependency_wait_seconds NUMBER(10);
ALTER TABLE executions ADD dependency_timeout_at NUMBER(19);
ALTER TABLE executions ADD dependency_check_at NUMBER(19);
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
