-- V8: 降级标记（B-7）
-- 上游转写不可用或积压超容量时**不阻断通话**（追溯优先），但必须留下"这通没被实时稽查完整覆盖"的证据，
-- 否则事后看起来一切正常，实际漏检。会话结束后按该标记自动补一次质检。
alter table call_session add column degraded boolean not null default false;
alter table call_session add column degraded_reason varchar(64) null;
