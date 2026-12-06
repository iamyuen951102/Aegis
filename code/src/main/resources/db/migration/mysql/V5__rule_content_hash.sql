-- V5: 规则内容哈希（E-3）
-- 同版本号内容是否被改过，只能靠内容哈希判断；留痕后复现时比对，不一致即明确报"无法复现"。
alter table call_session add column rule_content_hash varchar(64) null;
alter table decision_event add column rule_content_hash varchar(64) null;
