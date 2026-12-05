-- V2: 会话元数据持久化（P1-4），由 Hibernate 6 按实体生成

create table call_session (ended_at timestamp(6) with time zone, started_at timestamp(6) with time zone not null, updated_at timestamp(6) with time zone not null, session_id varchar(26) not null, rule_version varchar(32) not null, agent_id varchar(64), case_id varchar(64) not null, tenant_id varchar(64) not null, status enum ('ABORTED','ACTIVE','COMPLETED') not null, primary key (session_id));
create index idx_session_tenant_status on call_session (tenant_id, status);
create index idx_session_updated on call_session (status, updated_at);
