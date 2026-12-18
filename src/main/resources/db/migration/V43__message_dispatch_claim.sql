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
