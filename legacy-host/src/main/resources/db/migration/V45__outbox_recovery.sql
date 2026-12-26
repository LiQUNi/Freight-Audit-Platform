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
