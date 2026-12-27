-- V3-05-B：dispute 独立业务模式。由宿主 V1/V6/V9/V11/V12/V13/V19 中属于 dispute 的表裁剪而来：
-- 1) 金额权威整体迁入：confirmed_difference/case_allocation/dispute_case/carrier_decision/refund_entry，
--    外键在本库内闭合；不再引用 audit 的 charge_line/shipment_result/audit_run（跨库引用改为本地只读快照列，见 V2）。
-- 2) 主键保持 UUID 原值：audit 的 source_claim_guard.bound_case_id/bound_allocation_id 迁移后仍然有效。
-- 3) 状态集合、金额约束、唯一索引、行级乐观版本与原库一致；本迁移不放宽任何业务口径。
-- 4) 七张表全部 FORCE ROW LEVEL SECURITY，租户只来自请求内已验证的 audit.tenant。

create table dispute_case(
  id uuid primary key,
  run_id uuid,
  tracking_id varchar(150),
  status varchar(30) not null default 'PENDING_REVIEW',
  version bigint not null default 0,
  draft text,
  draft_by varchar(80),
  returned_reason varchar(400),
  approved_by varchar(80),
  updated_at timestamptz not null default now(),
  space varchar(100) not null,
  case_source varchar(20) not null default 'LEGACY' check(case_source in ('LEGACY','RELATION')),
  currency varchar(3) check(currency in ('CNY','USD')),
  claim_amount numeric(20,2) check(claim_amount is null or (claim_amount>=0 and scale(claim_amount)<=2)),
  title varchar(200),
  created_by varchar(80),
  tracking_snapshot varchar(150),
  submitted_by varchar(80),
  submitted_at timestamptz,
  approved_at timestamptz,
  registered_at timestamptz,
  registered_reference varchar(160),
  closed_at timestamptz,
  close_reason varchar(400),
  reopened_at timestamptz,
  reopen_reason varchar(400),
  unique(space,id),
  unique(run_id,tracking_id),
  constraint dispute_case_status_check check(status in
    ('PENDING_REVIEW','DISPUTE_SENT','DRAFT','RETURNED','APPROVED','REGISTERED','IN_PROGRESS','CLOSED','CANCELLED')),
  constraint dispute_case_relation_fields check(case_source='LEGACY' or
    (currency is not null and claim_amount is not null and title is not null and length(btrim(title))>0 and created_by is not null))
);
create index case_run_idx on dispute_case(run_id,status);
create index dispute_case_source on dispute_case(space,case_source,status);
create index dispute_case_space_recent on dispute_case(space,updated_at desc);

-- 确认差额：同一稳定收费行+义务至多一条；金额一旦确认不再被后续复算静默改写（触发器见下）。
create table confirmed_difference(
  id uuid primary key,
  space varchar(100) not null,
  charge_line_id uuid not null,
  obligation_key varchar(300) not null,
  currency varchar(3) not null check(currency in ('CNY','USD')),
  confirmed_amount numeric(20,2) not null check(confirmed_amount>=0 and scale(confirmed_amount)<=2),
  version bigint not null default 0 check(version>=0),
  reason text not null,
  assessment_id uuid,
  confirmed_by varchar(80),
  confirmed_at timestamptz not null default now(),
  unique(space,id),
  unique(space,charge_line_id,obligation_key)
);
create index confirmed_difference_line on confirmed_difference(space,charge_line_id);

create table case_allocation(
  id uuid primary key,
  space varchar(100) not null,
  case_id uuid not null,
  difference_id uuid not null,
  amount numeric(20,2) not null check(amount>0 and scale(amount)<=2),
  state varchar(20) not null check(state in ('RESERVED','REGISTERED','RELEASED')),
  created_at timestamptz not null default now(),
  unique(space,id),
  foreign key(space,case_id) references dispute_case(space,id),
  foreign key(space,difference_id) references confirmed_difference(space,id)
);
create index allocation_difference on case_allocation(space,difference_id,state);
create index case_allocation_case on case_allocation(space,case_id,state);
-- 同一差额同一案件至多一个有效占用；RELEASED 保留为历史。
create unique index case_allocation_active on case_allocation(space,difference_id,case_id)
 where state in ('RESERVED','REGISTERED');

create table carrier_decision(
  case_id uuid primary key references dispute_case(id),
  space varchar(100) not null,
  reference varchar(100) not null,
  accepted numeric(20,2) not null check(accepted>=0),
  rejected numeric(20,2) not null check(rejected>=0),
  reason varchar(400) not null,
  actor varchar(80) not null,
  created_at timestamptz not null default now(),
  unique(space,reference),
  unique(space,case_id),
  foreign key(space,case_id) references dispute_case(space,id)
);

create table refund_entry(
  id uuid primary key,
  space varchar(100) not null,
  case_id uuid not null,
  reference varchar(100) not null,
  amount numeric(20,2) not null check(amount<>0),
  reversal_of uuid unique,
  actor varchar(80) not null,
  note varchar(400) not null,
  created_at timestamptz not null default now(),
  unique(space,id),
  unique(space,reference),
  check((reversal_of is null)=(amount>0)),
  foreign key(space,case_id) references carrier_decision(space,case_id),
  foreign key(space,reversal_of) references refund_entry(space,id)
);
create index refund_case on refund_entry(case_id);

-- 旧登记指纹：算法与 audit 侧 shipment_result.claim_fingerprint 相同，但只接受 audit 提供的值，不在本库重算。
create table claim_registration(
  space varchar(100) not null,
  fingerprint text not null,
  case_id uuid not null,
  primary key(space,fingerprint),
  foreign key(space,case_id) references dispute_case(space,id)
);

create table legacy_case_mapping(
  space varchar(100) not null,
  case_id uuid not null,
  source varchar(10) not null default 'LEGACY' check(source='LEGACY'),
  original_status varchar(30) not null,
  original_version bigint not null,
  initial_state varchar(30) not null check(initial_state in ('PENDING_REVIEW','REGISTERED','IN_PROGRESS')),
  needs_evidence boolean not null default true,
  migrated_at timestamptz not null default now(),
  primary key(space,case_id),
  foreign key(space,case_id) references dispute_case(space,id)
);

-- 已确认金额/最终回执/到账流水/历史映射是资金事实：只允许插入，不允许就地改写或删除。
create function dispute_reject_fact_mutation() returns trigger language plpgsql as $$
begin
  raise exception '已确认的资金事实不可改写（%）',tg_table_name using errcode='23514';
end $$;

create trigger confirmed_difference_immutable before update or delete on confirmed_difference
 for each row execute function dispute_reject_fact_mutation();
create trigger carrier_decision_immutable before update or delete on carrier_decision
 for each row execute function dispute_reject_fact_mutation();
create trigger refund_entry_immutable before update or delete on refund_entry
 for each row execute function dispute_reject_fact_mutation();
create trigger legacy_case_mapping_immutable before update or delete on legacy_case_mapping
 for each row execute function dispute_reject_fact_mutation();

do $$
declare relation text;
begin
  foreach relation in array array['dispute_case','confirmed_difference','case_allocation','carrier_decision',
    'refund_entry','claim_registration','legacy_case_mapping'] loop
    execute format('alter table %I enable row level security',relation);
    execute format('alter table %I force row level security',relation);
    execute format('create policy tenant_boundary on %I using (space=nullif(current_setting(''audit.tenant'',true),'''')) with check (space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
  end loop;
end $$;

comment on table confirmed_difference is '确认差额（dispute 唯一写者）：额度上限只由本表与 case_allocation 计算，audit 的 source_claim_guard 不是金额账本';
comment on table claim_registration is 'LEGACY 登记指纹去重；指纹必须由 audit 提供（claimFingerprint），本库不重算';
comment on table legacy_case_mapping is '历史案件迁移映射：初始状态与需补证标记，迁移后不可改写';
