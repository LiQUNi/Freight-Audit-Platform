-- V3-04-C3：document ExtractionReady 的 audit 本地接收与候选投影。
-- 1) audit 以 eventId 幂等接收已签名事件，载荷摘要不同按 409 拒绝（与 V3-02 宿主 inbox 同语义）；
-- 2) 消费成功后只写 tariff_candidate_ref 引用快照（id/来源摘要/解析状态/用途），
--    候选正文、页图、原件字节仍以 document 为唯一权威；
-- 3) 不保存原件字节、模型原文或完整合同；不引用 document/identity 表。
create table audit_document_event_inbox(
  event_id uuid primary key,
  consumer varchar(40) not null,
  space varchar(100) not null,
  event_type varchar(60) not null,
  aggregate_id uuid not null,
  payload_digest char(64) not null check(payload_digest ~ '^[0-9a-f]{64}$'),
  payload jsonb not null,
  received_at timestamptz not null default now()
);
create index audit_document_event_space on audit_document_event_inbox(space,aggregate_id);
create index audit_document_event_candidate on audit_document_event_inbox((payload->'payload'->>'candidateId'));
create index audit_document_event_source on audit_document_event_inbox((payload->'payload'->>'sourceDocumentId'));

alter table audit_document_event_inbox enable row level security;
alter table audit_document_event_inbox force row level security;
create policy tenant_boundary on audit_document_event_inbox
  using(space=nullif(current_setting('audit.tenant',true),''))
  with check(space=nullif(current_setting('audit.tenant',true),''));

comment on table audit_document_event_inbox is 'document ExtractionReady 的 audit inbox：eventId 幂等，投影 tariff_candidate_ref';
comment on table tariff_candidate_ref is 'document 候选只读快照：正文/页图/字节归 document';
