-- V6: 数据生命周期与法律保全（C-2/C-6/C-7）
-- 三阶段：正常保留 -> 匿名化软删除（anonymized_at/deleted_at）-> 物理删除（deleted_at + 365 天）
-- legal_hold 为 true 时任何阶段都跳过：争议/申诉/调查中的证据不能被定时任务删掉。
alter table call_session add column legal_hold boolean default false not null;
alter table call_session add column anonymized_at timestamp(6) with time zone;
alter table call_session add column deleted_at timestamp(6) with time zone;

alter table violation add column legal_hold boolean default false not null;
alter table violation add column anonymized_at timestamp(6) with time zone;
alter table violation add column deleted_at timestamp(6) with time zone;

alter table decision_event add column legal_hold boolean default false not null;
alter table decision_event add column anonymized_at timestamp(6) with time zone;
alter table decision_event add column deleted_at timestamp(6) with time zone;

alter table audit_job add column legal_hold boolean default false not null;
alter table audit_job add column anonymized_at timestamp(6) with time zone;
alter table audit_job add column deleted_at timestamp(6) with time zone;
