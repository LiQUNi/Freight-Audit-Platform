-- V3-04-D：复算调度/容量/领取/诊断/恢复/消息领取/outbox/指标整段移植（宿主 V38～V48）。
-- 只依赖 audit 本域表（audit_run/reconciliation_dispatch/outbox）；不改写宿主历史迁移。

-- ===== V38__reconciliation_dispatch.sql =====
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

-- ===== V39__reconciliation_dispatch_capacity.sql =====
-- Short scheduler coordination; never held while rating or waiting on a network.
create table reconciliation_dispatch_capacity(space varchar(64) primary key);
alter table reconciliation_dispatch_capacity enable row level security;
alter table reconciliation_dispatch_capacity force row level security;
create policy reconciliation_dispatch_capacity_tenant on reconciliation_dispatch_capacity
 using(space=current_setting('audit.tenant',true)) with check(space=current_setting('audit.tenant',true));

create function audit_lock_dispatch_capacity(requested_space text) returns void
language plpgsql security definer set search_path=public,pg_temp set lock_timeout='500ms' as $$
begin
 if nullif(current_setting('audit.tenant',true),'') is distinct from requested_space then
  raise insufficient_privilege using message='调度空间与已验证身份不符';
 end if;
 insert into reconciliation_dispatch_capacity(space) values(requested_space) on conflict do nothing;
 perform 1 from reconciliation_dispatch_capacity where space=requested_space for update nowait;
exception when lock_not_available then
 raise exception using errcode='P0207',message='当前工作空间正在提交复算，请稍后重试';
end $$;
revoke all on function audit_lock_dispatch_capacity(text) from public;

-- ===== V40__reconciliation_dispatch_claim.sql =====
-- One short transaction mutex protects global/tenant scheduler occupancy across JVMs.
-- It is never used for calculation input locking or held for execution.
create function audit_claim_reconciliation_dispatch(requested_owner text)
returns table(id uuid,space varchar) language plpgsql security definer
set search_path=public,pg_temp set lock_timeout='500ms' as $$
declare chosen reconciliation_dispatch%rowtype;
begin
 if requested_owner is null or length(requested_owner) not between 8 and 120 then
  raise invalid_parameter_value using message='调度执行者标识无效';
 end if;
 if not pg_try_advisory_xact_lock(824701,2) then return; end if;
 -- A live calculation owns its occupancy even if a scheduler heartbeat was delayed.
 update reconciliation_dispatch d set claim_until=r.lease_expires_at+interval '5 seconds'
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state='CLAIMED'
  and r.status='RUNNING' and r.lease_expires_at>clock_timestamp()
  and d.claim_until<r.lease_expires_at;
 update reconciliation_dispatch d set state='DONE',claim_owner=null,claim_until=null,updated_at=now()
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state in ('READY','CLAIMED')
  and r.status in ('COMPLETED','CANCELLED');
 -- Lost scheduler claims are bounded retries, not new scheduling generations.
 update reconciliation_dispatch d set state=case when d.attempts>=3 then 'DEAD' else 'READY' end,
  claim_owner=null,claim_until=null,available_at=clock_timestamp()+interval '5 seconds',
  updated_at=now(),last_error_code='CLAIM_EXPIRED'
 where d.state='CLAIMED' and d.claim_until<=clock_timestamp()
  and not exists(select 1 from audit_run r where r.space=d.space and r.id=d.run_id
    and r.status='RUNNING' and r.lease_expires_at>clock_timestamp());
 update audit_run r set status='FAILED',error='调度重试已耗尽，请检查任务后手工继续复算',
  lease_owner=null,lease_expires_at=null,finished_at=now()
 where r.status in ('QUEUED','INTERRUPTED','FAILED') and exists(
  select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id
   and d.state='DEAD' and d.last_error_code='CLAIM_EXPIRED'
   and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation));
 if (select count(*) from reconciliation_dispatch d where d.state='CLAIMED')>=2 then return; end if;
 select d.* into chosen from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id
 where d.state='READY' and d.available_at<=clock_timestamp() and d.attempts<3
  and (r.status in ('QUEUED','FAILED','INTERRUPTED') or (r.status='RUNNING' and coalesce(r.lease_expires_at,'-infinity')<=clock_timestamp()))
  and not exists(select 1 from reconciliation_dispatch active where active.space=d.space and active.state='CLAIMED')
 order by d.available_at,d.created_at,d.id for update of d skip locked limit 1;
 if not found then return; end if;
 update reconciliation_dispatch d set state='CLAIMED',attempts=d.attempts+1,claim_owner=requested_owner,
  claim_until=clock_timestamp()+interval '600 seconds',updated_at=now() where d.space=chosen.space and d.id=chosen.id;
 return query select chosen.id,chosen.space;
end $$;
revoke all on function audit_claim_reconciliation_dispatch(text) from public;

-- ===== V41__dispatch_exhaustion_diagnostics.sql =====
-- One short transaction mutex protects global/tenant scheduler occupancy across JVMs.
-- It is never used for calculation input locking or held for execution.
create or replace function audit_claim_reconciliation_dispatch(requested_owner text)
returns table(id uuid,space varchar) language plpgsql security definer
set search_path=public,pg_temp set lock_timeout='500ms' as $$
#variable_conflict use_column
declare chosen reconciliation_dispatch%rowtype;
begin
 if requested_owner is null or length(requested_owner) not between 8 and 120 then
  raise invalid_parameter_value using message='调度执行者标识无效';
 end if;
 if not pg_try_advisory_xact_lock(824701,2) then return; end if;
 -- A live calculation owns its occupancy even if a scheduler heartbeat was delayed.
 update reconciliation_dispatch d set claim_until=r.lease_expires_at+interval '5 seconds'
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state='CLAIMED'
  and r.status='RUNNING' and r.lease_expires_at>clock_timestamp()
  and d.claim_until<r.lease_expires_at;
 update reconciliation_dispatch d set state='DONE',claim_owner=null,claim_until=null,updated_at=now()
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state in ('READY','CLAIMED')
  and r.status in ('COMPLETED','CANCELLED');
 -- Lost scheduler claims are bounded retries, not new scheduling generations.
 with expired as (
 update reconciliation_dispatch d set state=case when d.attempts>=3 then 'DEAD' else 'READY' end,
  claim_owner=null,claim_until=null,available_at=clock_timestamp()+interval '5 seconds',
  updated_at=now(),last_error_code='CLAIM_EXPIRED'
 where d.state='CLAIMED' and d.claim_until<=clock_timestamp()
  and not exists(select 1 from audit_run r where r.space=d.space and r.id=d.run_id
    and r.status='RUNNING' and r.lease_expires_at>clock_timestamp())
 returning d.space,d.id,d.run_id,d.state
 ), events as (
  insert into audit_event(space,actor,action,resource_id,detail)
  select e.space,'system','RECONCILIATION_DISPATCH_EXHAUSTED',e.run_id::text,
   jsonb_build_object('dispatch',e.id,'reason','CLAIM_EXPIRED') from expired e where e.state='DEAD'
  returning id
 )
 insert into audit_alert(space,business_type,business_id,code,severity,message,detail)
 select e.space,'RECONCILIATION',coalesce(r.input_revision_id::text,e.run_id::text),
  'RUN_DISPATCH_FAILED','WARNING','调度重试已耗尽，请检查后手工继续复算',jsonb_build_object('run',e.run_id,'dispatch',e.id)
 from expired e join audit_run r on r.space=e.space and r.id=e.run_id
 where e.state='DEAD' and not r.cancel_requested
 on conflict(space,business_type,business_id,code) where state<>'RESOLVED'
 do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail;
 update audit_run r set status=case when r.cancel_requested then 'CANCELLED' else 'FAILED' end,
  cancelled_at=case when r.cancel_requested then now() else r.cancelled_at end,
  error=case when r.cancel_requested then '取消请求已确认，未发布半批结果' else '调度重试已耗尽，请检查任务后手工继续复算' end,
  lease_owner=null,lease_expires_at=null,finished_at=now()
 where (r.status in ('QUEUED','INTERRUPTED') or (r.status='RUNNING' and coalesce(r.lease_expires_at,'-infinity')<=clock_timestamp())) and exists(
  select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id
   and d.state='DEAD' and d.last_error_code='CLAIM_EXPIRED'
   and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation));
 if ((select count(*) from reconciliation_dispatch d where d.state='CLAIMED') +
     (select count(*) from audit_run r where r.input_revision_id is not null and r.status='RUNNING' and r.lease_expires_at>clock_timestamp()
      and not exists(select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id and d.state='CLAIMED')))>=2 then return; end if;
 select d.* into chosen from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id
 where d.state='READY' and d.available_at<=clock_timestamp() and d.attempts<3
  and (r.status in ('QUEUED','FAILED','INTERRUPTED') or (r.status='RUNNING' and coalesce(r.lease_expires_at,'-infinity')<=clock_timestamp()))
  and not exists(select 1 from reconciliation_dispatch active where active.space=d.space and active.state='CLAIMED')
  and not exists(select 1 from audit_run live where live.space=d.space and live.input_revision_id is not null and live.status='RUNNING' and live.lease_expires_at>clock_timestamp())
 order by d.available_at,d.created_at,d.id for update of d skip locked limit 1;
 if not found then return; end if;
 update reconciliation_dispatch d set state='CLAIMED',attempts=d.attempts+1,claim_owner=requested_owner,
  claim_until=clock_timestamp()+interval '600 seconds',updated_at=now() where d.space=chosen.space and d.id=chosen.id;
 return query select chosen.id,chosen.space;
end $$;
revoke all on function audit_claim_reconciliation_dispatch(text) from public;

-- ===== V42__recover_pre_dispatch_runs.sql =====
-- Preserve compatible S02-A checkpoints when upgrading to durable dispatch.
-- The worker still revalidates actual dependencies and current authorization.
insert into reconciliation_dispatch(space,run_id,generation,actor,organization_role,trigger_kind,created_at)
select r.space,r.id,1,r.request_actor,r.request_organization_role,r.request_kind,r.created_at
from audit_run r
where r.input_revision_id is not null and r.status in ('QUEUED','RUNNING')
 and r.implementation_id='parcel-relations-chunked-3'
 and r.input_manifest is not null and r.input_manifest->>'version'='1'
 and nullif(trim(r.request_actor),'') is not null and r.request_kind is not null
 and not exists(select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id)
on conflict(space,run_id,generation) do nothing;

with rejected as (
 update audit_run r set status='FAILED',finished_at=now(),
  error='旧排队任务缺少兼容的输入清单或请求身份，请重新复算'
 where r.input_revision_id is not null and r.status='QUEUED'
  and not exists(select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id)
 returning r.id,r.space,r.chunk_offset
)
insert into audit_event(space,actor,action,resource_id,detail)
select r.space,'system','RECONCILIATION_MIGRATION_REJECTED',r.id::text,
 jsonb_build_object('reason','INCOMPATIBLE_CHECKPOINT','offset',r.chunk_offset) from rejected r;

-- Failed/interrupted historical runs are explicitly manual, never silently reset.
update audit_run r set error='历史复算未完成，请核对版本与输入后手工继续或重新复算'
where r.input_revision_id is not null and r.status in ('FAILED','INTERRUPTED') and r.error is null
 and not exists(select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id);

-- ===== V43__message_dispatch_claim.sql =====
-- One short transaction mutex protects global/tenant scheduler occupancy across JVMs.
-- It is never used for calculation input locking or held for execution.
create or replace function audit_claim_reconciliation_dispatch_for(requested_owner text, requested_dispatch uuid)
returns table(id uuid,space varchar) language plpgsql security definer
set search_path=public,pg_temp set lock_timeout='500ms' as $$
#variable_conflict use_column
declare chosen reconciliation_dispatch%rowtype;
begin
 if requested_owner is null or length(requested_owner) not between 8 and 120 then
  raise invalid_parameter_value using message='调度执行者标识无效';
 end if;
 if not pg_try_advisory_xact_lock(824701,2) then return; end if;
 -- A live calculation owns its occupancy even if a scheduler heartbeat was delayed.
 update reconciliation_dispatch d set claim_until=r.lease_expires_at+interval '5 seconds'
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state='CLAIMED'
  and r.status='RUNNING' and r.lease_expires_at>clock_timestamp()
  and d.claim_until<r.lease_expires_at;
 update reconciliation_dispatch d set state='DONE',claim_owner=null,claim_until=null,updated_at=now()
 from audit_run r where r.space=d.space and r.id=d.run_id and d.state in ('READY','CLAIMED')
  and r.status in ('COMPLETED','CANCELLED');
 -- Lost scheduler claims are bounded retries, not new scheduling generations.
 with expired as (
 update reconciliation_dispatch d set state=case when d.attempts>=3 then 'DEAD' else 'READY' end,
  claim_owner=null,claim_until=null,available_at=clock_timestamp()+interval '5 seconds',
  updated_at=now(),last_error_code='CLAIM_EXPIRED'
 where d.state='CLAIMED' and d.claim_until<=clock_timestamp()
  and not exists(select 1 from audit_run r where r.space=d.space and r.id=d.run_id
    and r.status='RUNNING' and r.lease_expires_at>clock_timestamp())
 returning d.space,d.id,d.run_id,d.state
 ), events as (
  insert into audit_event(space,actor,action,resource_id,detail)
  select e.space,'system','RECONCILIATION_DISPATCH_EXHAUSTED',e.run_id::text,
   jsonb_build_object('dispatch',e.id,'reason','CLAIM_EXPIRED') from expired e where e.state='DEAD'
  returning id
 )
 insert into audit_alert(space,business_type,business_id,code,severity,message,detail)
 select e.space,'RECONCILIATION',coalesce(r.input_revision_id::text,e.run_id::text),
  'RUN_DISPATCH_FAILED','WARNING','调度重试已耗尽，请检查后手工继续复算',jsonb_build_object('run',e.run_id,'dispatch',e.id)
 from expired e join audit_run r on r.space=e.space and r.id=e.run_id
 where e.state='DEAD' and not r.cancel_requested
 on conflict(space,business_type,business_id,code) where state<>'RESOLVED'
 do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail;
 update audit_run r set status=case when r.cancel_requested then 'CANCELLED' else 'FAILED' end,
  cancelled_at=case when r.cancel_requested then now() else r.cancelled_at end,
  error=case when r.cancel_requested then '取消请求已确认，未发布半批结果' else '调度重试已耗尽，请检查任务后手工继续复算' end,
  lease_owner=null,lease_expires_at=null,finished_at=now()
 where (r.status in ('QUEUED','INTERRUPTED') or (r.status='RUNNING' and coalesce(r.lease_expires_at,'-infinity')<=clock_timestamp())) and exists(
  select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id
   and d.state='DEAD' and d.last_error_code='CLAIM_EXPIRED'
   and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation));
 if ((select count(*) from reconciliation_dispatch d where d.state='CLAIMED') +
     (select count(*) from audit_run r where r.input_revision_id is not null and r.status='RUNNING' and r.lease_expires_at>clock_timestamp()
      and not exists(select 1 from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id and d.state='CLAIMED')))>=2 then return; end if;
 select d.* into chosen from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id
 where (requested_dispatch is null or d.id=requested_dispatch) and d.state='READY' and d.available_at<=clock_timestamp() and d.attempts<3
  and not exists(select 1 from reconciliation_dispatch newer where newer.space=d.space and newer.run_id=d.run_id and newer.generation>d.generation)
  and (r.status in ('QUEUED','FAILED','INTERRUPTED') or (r.status='RUNNING' and coalesce(r.lease_expires_at,'-infinity')<=clock_timestamp()))
  and not exists(select 1 from reconciliation_dispatch active where active.space=d.space and active.state='CLAIMED')
  and not exists(select 1 from audit_run live where live.space=d.space and live.input_revision_id is not null and live.status='RUNNING' and live.lease_expires_at>clock_timestamp())
 order by d.available_at,d.created_at,d.id for update of d skip locked limit 1;
 if not found then return; end if;
 update reconciliation_dispatch d set state='CLAIMED',attempts=d.attempts+1,claim_owner=requested_owner,
  claim_until=clock_timestamp()+interval '600 seconds',updated_at=now() where d.space=chosen.space and d.id=chosen.id;
 return query select chosen.id,chosen.space;
end $$;
revoke all on function audit_claim_reconciliation_dispatch_for(text,uuid) from public;

-- ===== V44__reconciliation_outbox.sql =====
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

-- ===== V45__outbox_recovery.sql =====
-- Reconciliation is transport recovery only. It never executes a run in rabbit mode.
create function audit_reconcile_reconciliation_outbox(broker_backlog boolean) returns void language plpgsql security definer
set search_path=public,pg_temp set lock_timeout='500ms' as $$
begin
 -- Reuse the fenced occupancy/expired-claim repair without selecting any execution.
 perform * from audit_claim_reconciliation_dispatch_for('outbox-recovery', '00000000-0000-0000-0000-000000000000'::uuid);
 -- SENT + READY after fifteen minutes is suspicious, not proof that the broker lost it.
 -- A bounded same-event wakeup tolerates duplicates; three repairs then visible DEAD.
 update reconciliation_outbox o set status='PENDING',next_attempt_at=clock_timestamp(),
  recovery_count=o.recovery_count+1,last_error_code='CONSUMPTION_UNOBSERVED'
 from reconciliation_dispatch d where d.space=o.space and d.id=o.dispatch_id
  and d.state='READY' and d.available_at<=clock_timestamp() and o.status='SENT'
  and o.sent_at<clock_timestamp()-interval '15 minutes' and o.recovery_count<3 and broker_backlog=false;
 -- Backlog or an unknown broker state is not evidence of a lost message.
 -- Keep the event and expose the delay once, instead of multiplying queued deliveries.
 with delayed as (
 insert into audit_alert(space,business_type,business_id,code,severity,message,detail)
 select o.space,'RECONCILIATION',coalesce(r.input_revision_id::text,r.id::text),'RUN_QUEUE_DELAYED','WARNING',
  '复算消息等待较久，请检查消息服务及队列积压；系统未因等待时间重复发布',
  jsonb_build_object('run',r.id,'event',o.event_id,'brokerState',case when broker_backlog then 'BACKLOG' else 'UNKNOWN' end)
 from reconciliation_outbox o join reconciliation_dispatch d on d.space=o.space and d.id=o.dispatch_id
 join audit_run r on r.space=d.space and r.id=d.run_id
 where broker_backlog is distinct from false and o.status='SENT' and o.sent_at<clock_timestamp()-interval '15 minutes'
  and d.state='READY' and r.status not in ('COMPLETED','CANCELLED')
 on conflict(space,business_type,business_id,code) where state<>'RESOLVED' do nothing
 returning space,business_id,detail
 ) insert into audit_event(space,actor,action,resource_id,detail)
 select space,'system','RECONCILIATION_QUEUE_DELAYED',business_id,detail from delayed;
 with dead as (
 update reconciliation_outbox o set status='DEAD',lease_owner=null,lease_until=null,
  last_error_code=case when o.attempts>=10 then 'PUBLISH_EXHAUSTED' else 'CONSUMPTION_UNOBSERVED' end
 where (o.status='SENDING' and o.lease_until<=clock_timestamp() and o.attempts>=10)
  or (o.status='PENDING' and o.attempts>=10)
  or (o.status='SENT' and broker_backlog=false and o.recovery_count>=3 and o.sent_at<clock_timestamp()-interval '15 minutes'
    and exists(select 1 from reconciliation_dispatch d where d.space=o.space and d.id=o.dispatch_id and d.state='READY'))
 returning o.*
 ), events as (
 insert into audit_event(space,actor,action,resource_id,detail)
 select space,'system','RECONCILIATION_OUTBOX_DEAD',run_id::text,
  jsonb_build_object('event',event_id,'code',last_error_code) from dead returning id
 )
 insert into audit_alert(space,business_type,business_id,code,severity,message,detail)
 select e.space,'RECONCILIATION',coalesce(r.input_revision_id::text,e.run_id::text),'RUN_OUTBOX_DEAD','WARNING',
  '复算消息分发已停止重试，请检查消息服务后由有权限账号手工继续',
  jsonb_build_object('event',e.event_id,'dispatch',e.dispatch_id,'code',e.last_error_code)
 from dead e join audit_run r on r.space=e.space and r.id=e.run_id
 where r.status not in ('COMPLETED','CANCELLED')
 on conflict(space,business_type,business_id,code) where state<>'RESOLVED'
 do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail;
 update audit_run r set error='复算消息分发已停止重试，请检查消息服务后手工继续'
 where r.status='QUEUED' and exists(select 1 from reconciliation_outbox o
  join reconciliation_dispatch d on d.space=o.space and d.id=o.dispatch_id
  where o.space=r.space and o.run_id=r.id and o.status='DEAD' and d.state='READY'
   and not exists(select 1 from reconciliation_dispatch newer where newer.space=d.space
    and newer.run_id=d.run_id and newer.generation>d.generation));
end $$;
revoke all on function audit_reconcile_reconciliation_outbox(boolean) from public;

-- ===== V46__reconciliation_metrics.sql =====
-- Low-cardinality operational aggregates for scheduling metrics. No tenant rows or payloads are exposed.
create function audit_reconciliation_metrics() returns jsonb language sql security definer stable
set search_path=public,pg_temp as $$
 select jsonb_build_object(
  'outboxPending',(select count(*) from reconciliation_outbox where status in ('PENDING','SENDING')),
  'outboxDead',(select count(*) from reconciliation_outbox where status='DEAD'),
  'dispatchReady',(select count(*) from reconciliation_dispatch where state='READY'),
  'dispatchClaimed',(select count(*) from reconciliation_dispatch where state='CLAIMED'),
  'dispatchDead',(select count(*) from reconciliation_dispatch where state='DEAD'),
  'oldestPendingAgeSeconds',coalesce((select extract(epoch from (clock_timestamp()-min(created_at)))
   from reconciliation_outbox where status in ('PENDING','SENDING')),0)
 )
$$;
revoke all on function audit_reconciliation_metrics() from public;

-- ===== V47__dispatch_claim_horizon.sql =====
-- Align a live dispatch claim horizon with the configured run lease without granting the runtime role
-- direct DML on scheduling tables. Only the current tenant's active lease owner may extend its claim.
create or replace function audit_align_reconciliation_dispatch_claim(requested_run uuid, requested_lease_seconds integer)
returns boolean language plpgsql security definer
set search_path=public,pg_temp as $$
declare target_space varchar;
begin
 if requested_run is null or requested_lease_seconds is null or requested_lease_seconds not between 1 and 86400 then
  raise invalid_parameter_value using message='租约参数无效';
 end if;
 select r.space into target_space from audit_run r
  where r.id=requested_run and r.space=nullif(current_setting('audit.tenant',true),'');
 if target_space is null then return false; end if;
 update reconciliation_dispatch d
  set claim_until=clock_timestamp()+(requested_lease_seconds*interval '1 second')+interval '5 seconds',updated_at=now()
  where d.space=target_space and d.run_id=requested_run and d.state='CLAIMED'
   and exists(select 1 from audit_run r where r.space=d.space and r.id=d.run_id
     and r.status='RUNNING' and r.lease_owner=d.claim_owner);
 return found;
end $$;
revoke all on function audit_align_reconciliation_dispatch_claim(uuid,integer) from public;

-- ===== V48__dispatch_claim_horizon_tenant.sql =====
-- A run lease owner and a dispatch claim owner are different identities; align the horizon
-- for the current tenant's active RUNNING run without requiring equal owner names.
create or replace function audit_align_reconciliation_dispatch_claim(requested_run uuid, requested_lease_seconds integer)
returns boolean language plpgsql security definer
set search_path=public,pg_temp as $$
declare target_space varchar;
begin
 if requested_run is null or requested_lease_seconds is null or requested_lease_seconds not between 1 and 86400 then
  raise invalid_parameter_value using message='租约参数无效';
 end if;
 select r.space into target_space from audit_run r
  where r.id=requested_run and r.status='RUNNING'
   and r.space=nullif(current_setting('audit.tenant',true),'');
 if target_space is null then return false; end if;
 update reconciliation_dispatch d
  set claim_until=clock_timestamp()+(requested_lease_seconds*interval '1 second')+interval '5 seconds',updated_at=now()
  where d.space=target_space and d.run_id=requested_run and d.state='CLAIMED';
 return found;
end $$;
revoke all on function audit_align_reconciliation_dispatch_claim(uuid,integer) from public;
