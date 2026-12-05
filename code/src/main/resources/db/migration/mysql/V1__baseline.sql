-- Aegis 基线 schema（由 Hibernate 6 按实体生成，避免手工 DDL 与实体漂移）
-- 生成方式：jakarta.persistence.schema-generation.scripts.action=create + {dialect}
-- 变更规则：已发布的迁移文件不可修改；后续变更新增 V2__xxx.sql

create table audit_job (failed_sessions integer not null, processed_sessions integer not null, sessions_with_findings integer not null, total_sessions integer not null, completed_at datetime(6), started_at datetime(6), submitted_at datetime(6) not null, job_id varchar(26) not null, rule_version varchar(32) not null, tenant_id varchar(64) not null, error varchar(512), results_json mediumtext, state enum ('COMPLETED','FAILED','PENDING','RUNNING') not null, primary key (job_id)) engine=InnoDB;
create table blacklist_change_log (occurred_at datetime(6) not null, change_id varchar(36) not null, operator varchar(64), tenant_id varchar(64) not null, subject varchar(128) not null, action enum ('ADD','REMOVE') not null, primary key (change_id)) engine=InnoDB;
create table decision_event (cost_ms integer, occurred_at datetime(6) not null, result varchar(16) not null, severity varchar(16), stage varchar(16) not null, subject_type varchar(16) not null, decision_id varchar(26) not null, rule_version varchar(32) not null, input_hash varchar(64) not null, subject_id varchar(64) not null, tenant_id varchar(64) not null, rule_ids varchar(256), hits_json mediumtext not null, input_snapshot mediumtext not null, primary key (decision_id)) engine=InnoDB;
create table decision_outbox (retry_count integer not null, created_at datetime(6) not null, id bigint not null auto_increment, lease_until datetime(6), next_retry_at datetime(6), sent_at datetime(6), decision_id varchar(26) not null, lease_owner varchar(64), last_error varchar(512), payload mediumtext not null, status enum ('FAILED','NEW','PROCESSING','SENT') not null, primary key (id)) engine=InnoDB;
create table precheck_limits_config (agent_daily integer not null, agent_window_hours integer not null, agent_window_limit integer not null, case_daily integer not null, case_window_hours integer not null, case_window_limit integer not null, fail_closed_on_error bit not null, phone_daily integer not null, phone_window_hours integer not null, phone_window_limit integer not null, phone_min_interval_minutes bigint not null, updated_at datetime(6) not null, config_id varchar(32) not null, updated_by varchar(64), zone_id varchar(64) not null, primary key (config_id)) engine=InnoDB;
create table violation (occurred_at datetime(6) not null, window_seq bigint not null, severity varchar(16) not null, speaker varchar(16) not null, session_id varchar(26) not null, violation_id varchar(26) not null, rule_id varchar(32) not null, case_id varchar(64) not null, tenant_id varchar(64) not null, actions varchar(128) not null, legal_basis varchar(256), message varchar(256) not null, snippet mediumtext, primary key (violation_id)) engine=InnoDB;
create index idx_decision_subject on decision_event (tenant_id, subject_type, subject_id, occurred_at);
create index idx_decision_rule on decision_event (rule_ids);
create index idx_decision_stage on decision_event (stage, result, occurred_at);
create index idx_outbox_status on decision_outbox (status, next_retry_at);
create index idx_outbox_lease on decision_outbox (status, lease_until);
create index idx_violation_session on violation (session_id, occurred_at);
create index idx_violation_tenant on violation (tenant_id, occurred_at);
create index idx_violation_rule on violation (rule_id, severity);
