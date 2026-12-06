-- V7: 误判复核（M-3）
-- 只追加：人工复核结论不修改原判定。账本不可变（README 卖点），
-- 查询时把"原判 + 最近一次复核"一起展示，两者冲突时以复核为生效结论但不覆盖原记录。
create table decision_review (
    review_id varchar(26) not null,
    tenant_id varchar(64) not null,
    session_id varchar(26) not null,
    target_type varchar(16) not null,
    target_id varchar(64) not null,
    conclusion varchar(32) not null,
    reviewer varchar(64) not null,
    reason varchar(512),
    reviewed_at timestamp(6) with time zone not null,
    primary key (review_id)
);
create index idx_review_session on decision_review (session_id, reviewed_at);
create index idx_review_tenant on decision_review (tenant_id, reviewed_at);
