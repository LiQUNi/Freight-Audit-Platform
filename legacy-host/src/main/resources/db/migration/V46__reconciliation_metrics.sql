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
