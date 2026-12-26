-- V3-02-C：同步提取候选的即时交接与 runtime 角色可发布。
-- document_outbox 是跨空间发布队列：发布器（security definer 函数）读取全部待发事件，
-- 取消 FORCE 后维护 owner 可跨空间读取；runtime 直连仍只看到本空间行（策略不变）。
alter table document_outbox no force row level security;

create function document_outbox_event(p_event uuid)
returns table(event_id uuid,space varchar,event_type varchar,aggregate_id uuid,aggregate_version int,
 payload text,attempts int,published_at timestamptz,created_at timestamptz)
language sql security definer set search_path=public,pg_temp as $$
 select event_id,space,event_type,aggregate_id,aggregate_version,payload::text,attempts,published_at,created_at
 from document_outbox where event_id=p_event
$$;

-- 推进交接状态前把租户上下文设为该事件的空间，使 document_task 的租户策略在
-- definer 内可判定；不再依赖调用方是否已建立租户事务。
create or replace function document_outbox_delivered(event uuid) returns boolean
language plpgsql security definer set search_path=public,pg_temp as $$
declare task uuid;sp varchar;changed integer;
begin
 select space,aggregate_id into sp,task from document_outbox where event_id=event;
 if sp is not null then perform set_config('audit.tenant',sp,true); end if;
 update document_outbox set published_at=now(),attempts=attempts+1,last_error=''
  where event_id=event and published_at is null;
 get diagnostics changed=row_count;
 if task is not null then
  update document_task set handoff_status='DELIVERED',handoff_error=''
   where id=task and status='READY' and handoff_status in ('PENDING','FAILED');
 end if;
 return changed=1;
end $$;

create or replace function document_outbox_failed(event uuid,error varchar) returns boolean
language plpgsql security definer set search_path=public,pg_temp as $$
declare task uuid;sp varchar;
begin
 select space,aggregate_id into sp,task from document_outbox where event_id=event;
 if sp is not null then perform set_config('audit.tenant',sp,true); end if;
 update document_outbox set attempts=attempts+1,last_error=left(coalesce(error,''),200) where event_id=event;
 if task is not null then
  update document_task set handoff_status='FAILED',handoff_error=left(coalesce(error,''),200),
   handoff_attempts=handoff_attempts+1
   where id=task and status='READY' and handoff_status='PENDING';
 end if;
 return true;
end $$;

revoke all on function document_outbox_event(uuid),document_outbox_delivered(uuid),
 document_outbox_failed(uuid,varchar) from public;
