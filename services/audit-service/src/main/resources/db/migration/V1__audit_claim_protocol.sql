-- V3-04-B：FIN 准入 / 源变更保护最小垂直链路。
-- 表名与 V3-04-C 目标一致，本迁移只建协议必需列；C 批以 V2+ 扩展为完整 audit 模式并迁入真实数据，
-- 不改本文件（Flyway 校验和不可变）。金额权威不在本库：这里不建 confirmed_difference/case_allocation。

create table audit_run(
  id uuid primary key,
  space varchar(100) not null,
  status varchar(30) not null,
  input_revision_id uuid,
  created_at timestamptz not null default now(),
  unique(space,id)
);

create table charge_line(
  id uuid primary key,
  space varchar(100) not null,
  statement_number varchar(80) not null default '',
  external_line_id varchar(120) not null default '',
  identity_status varchar(20) not null,
  source_version bigint not null default 1,
  created_at timestamptz not null default now(),
  unique(space,id)
);

create table charge_revision(
  id uuid primary key,
  space varchar(100) not null,
  charge_line_id uuid not null,
  line_kind varchar(20) not null default 'ORIGINAL',
  shipment_id uuid,
  fee_code varchar(40) not null default '',
  original_amount numeric(18,2) not null,
  unique(space,id),
  foreign key(space,charge_line_id) references charge_line(space,id)
);
create index charge_revision_line on charge_revision(space,charge_line_id);

create table charge_assessment(
  id uuid primary key,
  space varchar(100) not null,
  run_id uuid not null,
  charge_revision_id uuid not null,
  expected_charge_id uuid,
  difference numeric(18,2) not null,
  currency varchar(3) not null,
  calculation_state varchar(20) not null,
  quality varchar(20) not null,
  eligibility varchar(20) not null,
  unique(space,id),
  foreign key(space,run_id) references audit_run(space,id),
  foreign key(space,charge_revision_id) references charge_revision(space,id)
);
create index charge_assessment_run on charge_assessment(space,run_id);

create table charge_adjustment(
  id uuid primary key,
  space varchar(100) not null,
  source_revision_id uuid not null,
  target_revision_id uuid,
  state varchar(20) not null check(state in ('PENDING','CONFIRMED','REJECTED')),
  amount numeric(18,2) not null,
  reference_line varchar(120),
  created_by varchar(80) not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique(space,id),
  foreign key(space,source_revision_id) references charge_revision(space,id)
);
create index charge_adjustment_line on charge_adjustment(space,source_revision_id,state);

-- 持久许可：同一 space+charge_line+obligation 至多一行（唯一约束收敛并发首次请求）。
-- guard 不是金额账本：source_version 只用于检测获取后源事实变化，不记录金额上限。
create table source_claim_guard(
  space varchar(100) not null,
  charge_line_id uuid not null,
  obligation_key varchar(80) not null,
  claim_key varchar(160) not null,
  guard_token varchar(80) not null,
  source_version bigint not null,
  state varchar(20) not null check(state in ('ACTIVE','BOUND','RELEASED','EXPIRED')),
  expires_at timestamptz not null,
  bound_case_id uuid,
  bound_allocation_id uuid,
  release_reason varchar(200),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key(space,charge_line_id,obligation_key),
  constraint source_claim_guard_claim unique(claim_key),
  constraint source_claim_guard_bound check(state<>'BOUND' or bound_case_id is not null),
  foreign key(space,charge_line_id) references charge_line(space,id)
);
create index source_claim_guard_line_state on source_claim_guard(space,charge_line_id,state);

create table audit_event(
  id bigserial primary key,
  actor varchar(80) not null,
  action varchar(60) not null,
  resource_id varchar(120) not null,
  detail jsonb not null default '{}'::jsonb,
  space varchar(100) not null,
  created_at timestamptz not null default now()
);
create index audit_event_space on audit_event(space,id desc);

-- 租户边界只依赖请求内已验证的 audit.tenant（由 TenantScope 在每连接事务内设置），
-- 不查询身份表；跨租户读写返回 0 行/被拒绝，而不是靠应用过滤。
do $$
declare relation text;
begin
  foreach relation in array array['audit_run','charge_line','charge_revision','charge_assessment',
    'charge_adjustment','source_claim_guard','audit_event'] loop
    execute format('alter table %I enable row level security',relation);
    execute format('alter table %I force row level security',relation);
    execute format('create policy tenant_boundary on %I using (space=nullif(current_setting(''audit.tenant'',true),'''')) with check (space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
  end loop;
end $$;

comment on table source_claim_guard is 'FIN 索赔准入持久许可（04-B）：ACTIVE 可过期，BOUND 绑定案件后不自动释放，RELEASED 由调用方显式释放';
comment on table charge_adjustment is '本批最小源变更载体：写入与确认/驳回均受 source_claim_guard 保护';
