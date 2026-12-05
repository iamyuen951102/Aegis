-- V4: 质检任务执行租约（P1-7）
alter table audit_job add column lease_until timestamp(6) with time zone;
