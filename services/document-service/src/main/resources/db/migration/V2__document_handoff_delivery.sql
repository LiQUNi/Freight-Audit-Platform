-- V3-02-B：ExtractionReady 事务 outbox 的发布与交接状态推进。
-- 候选与 outbox 在同一本地事务写入；发布成功后 handoff_status 才推进为 DELIVERED，
-- 失败保留 FAILED 供重试，任务本身仍保持 READY（解析事实不可覆盖）。

create function document_outbox_pending(limit_count int)
returns table(event_id uuid,space varchar,event_type varchar,aggregate_id uuid,aggregate_version int,
 payload text,attempts int,created_at timestamptz)
language sql security definer set search_path=public,pg_temp as $$
 select event_id,space,event_type,aggregate_id,aggregate_version,payload::text,attempts,created_at
 from document_outbox where published_at is null order by id limit greatest(1,least(limit_count,50))
$$;

-- 宿主确认消费（含幂等重复确认）后推进任务交接状态；重复发布不会产生第二个交接事实。
create function document_outbox_delivered(event uuid) returns boolean
language plpgsql security definer set search_path=public,pg_temp as $$
declare task uuid;changed integer;
begin
 update document_outbox set published_at=now(),attempts=attempts+1,last_error=''
  where event_id=event and published_at is null;
 get diagnostics changed=row_count;
 select aggregate_id into task from document_outbox where event_id=event;
 if task is not null then
  update document_task set handoff_status='DELIVERED',handoff_error=''
   where id=task and status='READY' and handoff_status in ('PENDING','FAILED');
 end if;
 return changed=1;
end $$;

create function document_outbox_failed(event uuid,error varchar) returns boolean
language plpgsql security definer set search_path=public,pg_temp as $$
declare task uuid;
begin
 update document_outbox set attempts=attempts+1,last_error=left(coalesce(error,''),200) where event_id=event;
 select aggregate_id into task from document_outbox where event_id=event;
 if task is not null then
  update document_task set handoff_status='FAILED',handoff_error=left(coalesce(error,''),200),
   handoff_attempts=handoff_attempts+1
   where id=task and status='READY' and handoff_status='PENDING';
 end if;
 return true;
end $$;

revoke all on function document_outbox_pending(int),document_outbox_delivered(uuid),document_outbox_failed(uuid,varchar) from public;
