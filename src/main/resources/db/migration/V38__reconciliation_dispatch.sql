-- Durable scheduling intent; business execution remains fenced by audit_run.
create table reconciliation_dispatch(
 space varchar(64) not null,
 id uuid not null default gen_random_uuid(),
 run_id uuid not null,
 generation bigint not null check(generation>0),
 actor varchar(120) not null check(length(trim(actor))>0),
 organization_role varchar(30),
 trigger_kind varchar(30) not null check(trigger_kind in
  ('IMPORT','BILL_CONFIRM','RECALCULATE','ADJUST_CONFIRM','ADJUST_REJECT','DUPLICATE_REVIEW','RESUME')),
 state varchar(16) not null default 'READY' check(state in ('READY','CLAIMED','DONE','DEAD')),
 attempts int not null default 0 check(attempts>=0),
 available_at timestamptz not null default now(),
 claim_owner varchar(120),
 claim_until timestamptz,
 created_at timestamptz not null default now(),
 updated_at timestamptz not null default now(),
 last_error_code varchar(80),
 primary key(space,id),
 unique(id),
 unique(space,run_id,generation),
 foreign key(space,run_id) references audit_run(space,id),
 check((state='CLAIMED' and claim_owner is not null and claim_until is not null)
    or (state<>'CLAIMED' and claim_owner is null and claim_until is null))
);
create index reconciliation_dispatch_ready on reconciliation_dispatch(state,available_at,created_at,id);
create index reconciliation_dispatch_tenant on reconciliation_dispatch(space,run_id,generation desc);
alter table reconciliation_dispatch enable row level security;
alter table reconciliation_dispatch force row level security;
create policy reconciliation_dispatch_tenant on reconciliation_dispatch
 using(space=current_setting('audit.tenant',true))
 with check(space=current_setting('audit.tenant',true));
