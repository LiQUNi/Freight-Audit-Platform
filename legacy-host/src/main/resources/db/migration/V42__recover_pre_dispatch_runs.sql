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
