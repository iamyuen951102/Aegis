-- V4: 质检任务执行租约（P1-7）
alter table audit_job add column lease_until datetime(6) null;
