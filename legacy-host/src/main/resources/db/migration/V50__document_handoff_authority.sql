-- V3-02-B：过渡 authority 撤权序号与 document→宿主审核候选 inbox。
-- 两张表都是过渡宿主的技术表：只由已签名的内部端点写入，不保存密码、Session 或模型原文。
-- authority epoch 需要跨租户按 actor 单调递增；inbox 是跨空间接收后由 facade 按 space 过滤。
-- 因此沿用平台控制表的宽松策略（同 audit_quota_day），不把请求头 tenant 当作授权。

create table identity_revocation_epoch(
 actor varchar(80) primary key,
 epoch bigint not null check(epoch>=1),
 fingerprint char(64) not null,
 updated_at timestamptz not null default now()
);
alter table identity_revocation_epoch enable row level security;
create policy authority_epoch_control on identity_revocation_epoch for all using(true) with check(true);

create table document_event_inbox(
 event_id uuid primary key,
 consumer varchar(40) not null,
 space varchar(100) not null,
 event_type varchar(40) not null,
 aggregate_id uuid not null,
 payload_digest char(64) not null,
 payload jsonb not null check(jsonb_typeof(payload)='object'),
 received_at timestamptz not null default now()
);
create index document_event_inbox_space on document_event_inbox(space,aggregate_id);
create index document_event_inbox_candidate on document_event_inbox((payload->'payload'->>'candidateId'));
create index document_event_inbox_source on document_event_inbox((payload->'payload'->>'sourceDocumentId'));
alter table document_event_inbox enable row level security;
create policy document_event_inbox_control on document_event_inbox for all using(true) with check(true);

comment on table identity_revocation_epoch is '过渡 authority 撤权序号：按 actor 单调递增，仅由 /internal/identity/verify 维护';
comment on table document_event_inbox is 'document ExtractionReady 宿主 inbox：eventId 幂等，facade 按 space 过滤后使用';
