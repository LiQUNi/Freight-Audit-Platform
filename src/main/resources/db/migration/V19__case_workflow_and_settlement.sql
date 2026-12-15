-- D04: relation cases, approval workflow and settlement on the stable charge identity.
-- Legacy cases keep run/tracking and their historical status values; relation cases
-- carry their own currency/amount and are bound to confirmed differences by allocation.
alter table dispute_case alter column run_id drop not null;
alter table dispute_case alter column tracking_id drop not null;
alter table dispute_case add column case_source varchar(20) not null default 'LEGACY'
 check(case_source in ('LEGACY','RELATION'));
alter table dispute_case add column currency varchar(3) check(currency in ('CNY','USD'));
alter table dispute_case add column claim_amount numeric(20,2)
 check(claim_amount is null or (claim_amount>=0 and scale(claim_amount)<=2));
alter table dispute_case add column title varchar(200);
alter table dispute_case add column created_by varchar(80);
alter table dispute_case add column tracking_snapshot varchar(150);
alter table dispute_case add column submitted_by varchar(80);
alter table dispute_case add column submitted_at timestamptz;
alter table dispute_case add column approved_at timestamptz;
alter table dispute_case add column registered_at timestamptz;
alter table dispute_case add column registered_reference varchar(160);
alter table dispute_case add column closed_at timestamptz;
alter table dispute_case add column close_reason varchar(400);
alter table dispute_case add column reopened_at timestamptz;
alter table dispute_case add column reopen_reason varchar(400);
alter table dispute_case add constraint dispute_case_status_check check(status in
 ('PENDING_REVIEW','DISPUTE_SENT','DRAFT','RETURNED','APPROVED','REGISTERED','IN_PROGRESS','CLOSED','CANCELLED'));
alter table dispute_case add constraint dispute_case_relation_fields check(case_source='LEGACY' or
 (currency is not null and claim_amount is not null and title is not null and length(btrim(title))>0 and created_by is not null));
create index dispute_case_source on dispute_case(space,case_source,status);

-- The shared tenant trigger demanded a run for every case; relation cases have none.
create or replace function audit_parent_tenant() returns trigger language plpgsql as $$
declare parent_space varchar(100);
begin
  if tg_table_name='dispute_case' then
    if new.run_id is null then
      if new.space is null then raise foreign_key_violation using message='关系案件必须指定租户'; end if;
      return new;
    end if;
  end if;
  if tg_table_name='audit_run' then
    select space into parent_space from dataset where id=new.dataset_id;
  else
    select space into parent_space from audit_run where id=new.run_id;
  end if;
  if parent_space is null then raise foreign_key_violation using message='父记录不可访问或不存在'; end if;
  if new.space is null then new.space=parent_space; end if;
  if new.space<>parent_space then raise foreign_key_violation using message='禁止跨租户关联'; end if;
  return new;
end $$;

-- A confirmed difference records which assessment confirmed it; the amount itself is
-- fixed once and never silently rewritten by a later recalculation.
alter table confirmed_difference add column assessment_id uuid;
alter table confirmed_difference add column confirmed_by varchar(80);
alter table confirmed_difference add column confirmed_at timestamptz not null default now();
alter table confirmed_difference add foreign key(space,assessment_id) references charge_assessment(space,id);

-- One active allocation per (difference, case); released allocations stay as history.
create unique index case_allocation_active on case_allocation(space,difference_id,case_id)
 where state in ('RESERVED','REGISTERED');
create index case_allocation_case on case_allocation(space,case_id,state);
