-- Expand legacy relations before changing their business lifecycle in R4-04.
alter table dataset add unique(space,id);
alter table audit_run add column space varchar(100);
update audit_run r set space=d.space from dataset d where d.id=r.dataset_id;
alter table audit_run alter column space set not null;
alter table audit_run add unique(space,id);
alter table audit_run add foreign key(space,dataset_id) references dataset(space,id);

alter table shipment_result add column space varchar(100);
update shipment_result s set space=r.space from audit_run r where r.id=s.run_id;
alter table shipment_result alter column space set not null;
alter table shipment_result add unique(space,run_id,tracking_id);
alter table shipment_result add foreign key(space,run_id) references audit_run(space,id);

alter table dispute_case add column space varchar(100);
update dispute_case c set space=r.space from audit_run r where r.id=c.run_id;
alter table dispute_case alter column space set not null;
alter table dispute_case add unique(space,id);
alter table dispute_case add foreign key(space,run_id,tracking_id) references shipment_result(space,run_id,tracking_id);
alter table carrier_decision add foreign key(space,case_id) references dispute_case(space,id);
alter table claim_registration add foreign key(space,case_id) references dispute_case(space,id);
alter table refund_entry add unique(space,id);
alter table refund_entry add foreign key(space,reversal_of) references refund_entry(space,id);

-- Legacy inserts omit space. The trigger derives it from the actual parent;
-- explicitly supplied mismatches are rejected, never rewritten.
create function audit_parent_tenant() returns trigger language plpgsql as $$
declare parent_space varchar(100);
begin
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
create trigger audit_run_tenant before insert or update on audit_run for each row execute function audit_parent_tenant();
create trigger shipment_result_tenant before insert or update on shipment_result for each row execute function audit_parent_tenant();
create trigger dispute_case_tenant before insert or update on dispute_case for each row execute function audit_parent_tenant();

alter view recovery_balance set(security_invoker=true);

create table audit_schedule_directory(
  id uuid primary key references dataset(id) on delete cascade,
  space varchar(100) not null, scheduled boolean not null
);
create table audit_run_directory(
  id uuid primary key references audit_run(id) on delete cascade,
  space varchar(100) not null, status varchar(30) not null, job_execution_id bigint
);
insert into audit_schedule_directory select id,space,scheduled from dataset;
insert into audit_run_directory select id,space,status,job_execution_id from audit_run;
create function audit_sync_directory() returns trigger language plpgsql security definer set search_path=public,pg_temp as $$
begin
  if tg_table_name='dataset' then
    insert into audit_schedule_directory values(new.id,new.space,new.scheduled)
      on conflict(id) do update set space=excluded.space,scheduled=excluded.scheduled;
  else
    insert into audit_run_directory values(new.id,new.space,new.status,new.job_execution_id)
      on conflict(id) do update set space=excluded.space,status=excluded.status,job_execution_id=excluded.job_execution_id;
  end if;
  return new;
end $$;
create trigger dataset_directory after insert or update on dataset for each row execute function audit_sync_directory();
create trigger run_directory after insert or update on audit_run for each row execute function audit_sync_directory();

do $$
declare relation text;
begin
  foreach relation in array array['dataset','audit_run','shipment_result','dispute_case','audit_event',
    'extraction','claim_registration','carrier','tariff_version','tariff_candidate','carrier_decision','refund_entry'] loop
    execute format('alter table %I enable row level security',relation);
    execute format('alter table %I force row level security',relation);
    execute format('create policy tenant_boundary on %I using (space=nullif(current_setting(''audit.tenant'',true),'''')) with check (space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
  end loop;
end $$;

-- Scheduler directory exposes identities and timing metadata, never documents,
-- fees or result bodies. Each selected tenant is processed in its own scope.
create function audit_due_datasets() returns table(id uuid,space varchar) language sql security definer
set search_path=public,pg_temp as $$
  select id,space from audit_schedule_directory where scheduled
$$;
create function audit_open_runs() returns table(id uuid,space varchar,job_execution_id bigint) language sql security definer
set search_path=public,pg_temp as $$
  select id,space,job_execution_id from audit_run_directory where status in ('STARTING','RUNNING','FAILED')
$$;
revoke all on function audit_due_datasets(),audit_open_runs() from public;
