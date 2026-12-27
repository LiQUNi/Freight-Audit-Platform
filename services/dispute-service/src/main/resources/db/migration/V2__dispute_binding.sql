-- V3-05-B：源证据快照、绑定幂等键与本地事件表。
-- 拆库后 dispute 不再 JOIN audit 的 shipment_result/charge_line/charge_revision/carrier_statement：
-- 1) 运行期建案在本地事务内写入快照列（来源=audit 已发布快照，同事务与差额/占用一起提交）；
-- 2) 历史行由迁移导出时物化 requested_amount/requested_currency，之后冻结（A 报告 C1，已在 ADR 声明）；
-- 3) 快照只增不改：额度仍由 confirmed_difference/case_allocation 计算，快照不是额度。

alter table dispute_case add column requested_amount numeric(20,2)
  check(requested_amount is null or (requested_amount>=0 and scale(requested_amount)<=2));
alter table dispute_case add column requested_currency varchar(3) check(requested_currency is null or requested_currency in ('CNY','USD'));
alter table dispute_case add column evidence_digest char(64) check(evidence_digest is null or evidence_digest ~ '^[0-9a-f]{64}$');
alter table dispute_case add column source_unresolved boolean not null default false;
alter table dispute_case add column origin varchar(20) not null default 'RUNTIME' check(origin in ('RUNTIME','MIGRATED'));
alter table dispute_case add column migration_batch varchar(80);

alter table confirmed_difference add column charge_revision_id uuid;
alter table confirmed_difference add column charge_revision_no integer;
alter table confirmed_difference add column fee_code varchar(40);
alter table confirmed_difference add column original_amount numeric(20,2);
alter table confirmed_difference add column statement_number varchar(80);
alter table confirmed_difference add column external_line_id varchar(120);
alter table confirmed_difference add column shipment_id uuid;
alter table confirmed_difference add column tracking_normalized varchar(150);
alter table confirmed_difference add column identity_status varchar(20);
alter table confirmed_difference add column source_version bigint;
alter table confirmed_difference add column snapshot_hash char(64) check(snapshot_hash is null or snapshot_hash ~ '^[0-9a-f]{64}$');
alter table confirmed_difference add column source_unresolved boolean not null default false;
alter table confirmed_difference add column origin varchar(20) not null default 'RUNTIME' check(origin in ('RUNTIME','MIGRATED'));
alter table confirmed_difference add column migration_batch varchar(80);
create index confirmed_difference_revision on confirmed_difference(space,charge_revision_id);
create index confirmed_difference_unresolved on confirmed_difference(space,source_unresolved) where source_unresolved;

-- 本地事件流（C8）：与宿主 audit_event 同结构，只记本域动作；金额与状态不通过事件复制。
create table dispute_event(
  id bigserial primary key,
  actor varchar(80) not null,
  action varchar(60) not null,
  resource_id varchar(120) not null,
  detail jsonb not null default '{}'::jsonb,
  space varchar(100) not null,
  created_at timestamptz not null default now()
);
create index dispute_event_space on dispute_event(space,id desc);
create index dispute_event_resource on dispute_event(space,resource_id,id desc);

-- 建案尝试的幂等键（05-04）：同一 claimKey 至多建一案；绑定/释放失败留在本表重试，不靠消息最终一致掩盖超额。
create table claim_binding(
  space varchar(100) not null,
  claim_key varchar(160) not null,
  attempt_key varchar(120) not null,
  case_id uuid not null,
  allocation_id uuid,
  source_version bigint,
  guard_token varchar(80),
  state varchar(20) not null check(state in ('PENDING_BIND','BOUND','RELEASE_PENDING','RELEASED')),
  release_reason varchar(200),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key(space,claim_key),
  unique(space,attempt_key),
  foreign key(space,case_id) references dispute_case(space,id),
  foreign key(space,allocation_id) references case_allocation(space,id)
);
create index claim_binding_case on claim_binding(space,case_id);
create index claim_binding_retry on claim_binding(space,state) where state in ('PENDING_BIND','RELEASE_PENDING');

-- 兼容核销余额：原视图依赖 audit 的 shipment_result/dataset/audit_run，这里改用物化的 requested_* 并保留
-- “仅 DISPUTE_SENT”过滤（A 报告 C3/G1）。RELATION 案件不进入本视图，行为与现状一致。
create view recovery_balance as
select c.id,c.tracking_id,c.run_id,c.approved_by,c.updated_at,c.space,
 c.requested_currency as currency,c.requested_amount as requested,
 a.accepted,a.rejected,a.reference,a.reason,
 coalesce(sum(e.amount),0) as paid,
 a.accepted-coalesce(sum(e.amount),0) as remaining
from dispute_case c
left join carrier_decision a on a.case_id=c.id and a.space=c.space
left join refund_entry e on e.case_id=c.id and e.space=c.space
where c.status='DISPUTE_SENT'
group by c.id,a.case_id;
alter view recovery_balance set(security_invoker=true);

do $$
declare relation text;
begin
  foreach relation in array array['dispute_event','claim_binding'] loop
    execute format('alter table %I enable row level security',relation);
    execute format('alter table %I force row level security',relation);
    execute format('create policy tenant_boundary on %I using (space=nullif(current_setting(''audit.tenant'',true),'''')) with check (space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
  end loop;
end $$;

comment on column dispute_case.requested_amount is '旧案申诉额物化值（原先动态取 shipment_result.recoverable）；迁移后冻结，不再随复算变化';
comment on table claim_binding is 'FIN 准入绑定幂等键：PENDING_BIND/RELEASE_PENDING 由后台重试到 BOUND/RELEASED，不自动过期';
