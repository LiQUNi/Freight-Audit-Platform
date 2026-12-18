-- Every dispatch has one durable event, in the same source transaction, in either mode.
alter table reconciliation_dispatch add constraint dispatch_event_identity unique(space,id,run_id,generation);
create table reconciliation_outbox(
 space varchar(64) not null,
 event_id uuid not null default gen_random_uuid(),
 dispatch_id uuid not null,
 run_id uuid not null,
 generation bigint not null check(generation>0),
 event_type varchar(40) not null default 'RUN_REQUESTED' check(event_type='RUN_REQUESTED'),
 schema_version int not null default 1 check(schema_version=1),
 status varchar(16) not null default 'PENDING' check(status in ('PENDING','SENDING','SENT','DEAD')),
 attempts int not null default 0 check(attempts>=0),
 publish_count int not null default 0 check(publish_count>=0),
 recovery_count int not null default 0 check(recovery_count>=0),
 next_attempt_at timestamptz not null default now(),
 lease_owner varchar(120),lease_until timestamptz,
 created_at timestamptz not null default now(),sent_at timestamptz,
 last_error_code varchar(80),
 primary key(space,event_id),unique(event_id),unique(space,dispatch_id,event_type),
 foreign key(space,dispatch_id,run_id,generation) references reconciliation_dispatch(space,id,run_id,generation),
 check((status='SENDING' and lease_owner is not null and lease_until is not null)
    or (status<>'SENDING' and lease_owner is null and lease_until is null))
);
create index reconciliation_outbox_pending on reconciliation_outbox(status,next_attempt_at,event_id);
alter table reconciliation_outbox enable row level security;
alter table reconciliation_outbox force row level security;
create policy reconciliation_outbox_tenant on reconciliation_outbox
 using(space=current_setting('audit.tenant',true)) with check(space=current_setting('audit.tenant',true));

create function audit_dispatch_outbox() returns trigger language plpgsql set search_path=public,pg_temp as $$
begin
 insert into reconciliation_outbox(space,dispatch_id,run_id,generation)
 values(new.space,new.id,new.run_id,new.generation);
 return new;
end $$;
revoke all on function audit_dispatch_outbox() from public;
create trigger dispatch_outbox after insert on reconciliation_dispatch
 for each row execute function audit_dispatch_outbox();
insert into reconciliation_outbox(space,dispatch_id,run_id,generation)
 select space,id,run_id,generation from reconciliation_dispatch;

-- This directory exposes no actor or tenant data for a forged/mismatched envelope.
create function audit_message_dispatch(event uuid,dispatch uuid,run uuid,gen bigint)
returns table(space varchar) language sql security definer stable
set search_path=public,pg_temp as $$
 select o.space from reconciliation_outbox o join reconciliation_dispatch d
  on d.space=o.space and d.id=o.dispatch_id and d.run_id=o.run_id and d.generation=o.generation
 where o.event_id=event and o.dispatch_id=dispatch and o.run_id=run and o.generation=gen
  and (o.status<>'DEAD' or d.state in ('DONE','DEAD'))
$$;
revoke all on function audit_message_dispatch(uuid,uuid,uuid,bigint) from public;

create function audit_claim_reconciliation_outbox(requested_owner text)
returns table(space varchar,event_id uuid) language plpgsql security definer
set search_path=public,pg_temp set lock_timeout='500ms' as $$
#variable_conflict use_column
declare chosen reconciliation_outbox%rowtype;
begin
 if requested_owner is null or length(requested_owner) not between 8 and 120 then
  raise invalid_parameter_value using message='发布执行者标识无效';
 end if;
 -- A crashed publisher retries the same event ID. No broker wait inside this transaction.
 select o.* into chosen from reconciliation_outbox o
 where ((o.status='PENDING' and o.next_attempt_at<=clock_timestamp())
  or (o.status='SENDING' and o.lease_until<=clock_timestamp())) and o.attempts<10
 order by o.next_attempt_at,o.created_at,o.event_id for update skip locked limit 1;
 if not found then return; end if;
 update reconciliation_outbox o set status='SENDING',attempts=o.attempts+1,
  lease_owner=requested_owner,lease_until=clock_timestamp()+interval '15 seconds'
 where o.space=chosen.space and o.event_id=chosen.event_id;
 return query select chosen.space,chosen.event_id;
end $$;
revoke all on function audit_claim_reconciliation_outbox(text) from public;
