-- D03: link supplements/credits to their original charge and record duplicate review.
-- The adjustment keeps no amount of its own; the signed source revision is the only amount.
alter table charge_adjustment add column reference_statement varchar(160);
alter table charge_adjustment add column reference_line varchar(160);
alter table charge_adjustment add column resolved_by varchar(80);
alter table charge_adjustment add column resolved_at timestamptz;
create index charge_adjustment_pending on charge_adjustment(space,state) where state='PENDING';
create index charge_adjustment_target on charge_adjustment(space,target_revision_id) where state='CONFIRMED';

-- Duplicate confirmation is keyed by the stable charge line identity, so a later
-- amount revision or file rename does not create a new decision or a second claim.
create table charge_duplicate_review(
 id uuid primary key, space varchar(100) not null,
 charge_line_id uuid not null, canonical_line_id uuid not null,
 state varchar(20) not null check(state in ('CONFIRMED','REJECTED')),
 reason text not null, reviewed_by varchar(80) not null,
 version bigint not null default 0 check(version>=0),
 created_at timestamptz not null default now(),
 unique(space,id), unique(space,charge_line_id),
 foreign key(space,charge_line_id) references charge_line(space,id),
 foreign key(space,canonical_line_id) references charge_line(space,id),
 check(charge_line_id<>canonical_line_id)
);
create index charge_duplicate_review_state on charge_duplicate_review(space,state);
create trigger charge_duplicate_review_immutable before update or delete on charge_duplicate_review
 for each row execute function audit_reject_source_mutation();
alter table charge_duplicate_review enable row level security;
alter table charge_duplicate_review force row level security;
create policy tenant_boundary on charge_duplicate_review
 using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
