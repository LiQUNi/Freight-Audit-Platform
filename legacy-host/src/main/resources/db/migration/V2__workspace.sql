-- Single-owner private spaces coexist with the original internal team.
alter table app_user add column enabled boolean not null default true;
alter table app_user add column space varchar(100) not null default 'team';
update app_user set space='user:'||username, role='OWNER' where role='DEMO';
alter table dataset add column space varchar(100) not null default 'team';
alter table dataset add column scheduled boolean not null default false;
alter table dataset drop constraint dataset_kind_sha256_key;
alter table dataset add unique(space,kind,sha256);
alter table extraction add column space varchar(100) not null default 'team';
alter table audit_event add column space varchar(100) not null default 'team';
create index extraction_space_idx on extraction(space,created_at);
create index case_run_idx on dispute_case(run_id,status);
create table claim_registration(space varchar(100), fingerprint text, case_id uuid references dispute_case(id),primary key(space,fingerprint));
create table carrier(space varchar(100),code varchar(80),name varchar(120) not null,primary key(space,code));
create function claim_key(doc jsonb) returns text language sql immutable as $$
 select encode(sha256(convert_to(doc::text,'UTF8')),'hex')
$$;
insert into claim_registration
select 'team',claim_key(s.body),c.id from dispute_case c join shipment_result s using(run_id,tracking_id)
where c.status='DISPUTE_SENT' order by c.updated_at on conflict do nothing;
