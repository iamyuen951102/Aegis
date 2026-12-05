-- V3: 黑名单变更命令表（M-03 返工），由 Hibernate 6 按实体生成

create table blacklist_command (attempts integer not null, applied_at timestamp(6) with time zone, created_at timestamp(6) with time zone not null, next_attempt_at timestamp(6) with time zone, command_id varchar(36) not null, operator varchar(64), tenant_id varchar(64) not null, subject varchar(128) not null, last_error varchar(512), action enum ('ADD','REMOVE') not null, status enum ('APPLIED','FAILED','PENDING') not null, primary key (command_id));
create index idx_blacklist_cmd_retry on blacklist_command (status, next_attempt_at);
