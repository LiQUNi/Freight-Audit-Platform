-- D05/D06: unified 20 MiB document receipt with a persistent parse task, plus
-- paragraph/cell evidence for DOCX. Original bytes stay in source_document.
alter table tariff_candidate add column source_kind varchar(10) not null default 'PDF'
 check(source_kind in ('PDF','DOCX'));

create table document_task(
 space varchar(100) not null,
 id uuid not null,
 kind varchar(20) not null check(kind in ('CONTRACT_PDF','CONTRACT_DOCX')),
 status varchar(20) not null default 'QUEUED'
  check(status in ('QUEUED','RUNNING','READY','FAILED','CANCELLED')),
 sha256 char(64) not null check(sha256 ~ '^[0-9a-f]{64}$'),
 filename text not null, media_type varchar(100) not null,
 byte_size bigint not null check(byte_size between 1 and 20971520),
 source_document_id uuid not null,
 candidate_id uuid,
 progress_done int not null default 0 check(progress_done>=0),
 progress_total int not null default 0 check(progress_total between 0 and 500),
 diagnostic varchar(80) not null default '',
 metrics jsonb not null default '{}',
 attempts int not null default 0 check(attempts>=0),
 created_by varchar(80) not null,
 created_role varchar(20),
 created_at timestamptz not null default now(),
 started_at timestamptz, finished_at timestamptz,
 lease_owner varchar(120), lease_expires_at timestamptz,
 cancel_requested boolean not null default false,
 cancelled_by varchar(80), cancelled_at timestamptz,
 primary key(space,id),
 foreign key(space,source_document_id) references source_document(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id)
);
create index document_task_recent on document_task(space,created_at desc);
-- One receipt per tenant/content/kind while an attempt is pending or has
-- produced a candidate. A failed or cancelled attempt can be submitted again
-- without overwriting the original source_document row.
create unique index document_task_receipt on document_task(space,kind,sha256)
 where status in ('QUEUED','RUNNING','READY');

create table document_task_directory(
 id uuid primary key, space varchar(100) not null, kind varchar(20) not null,
 status varchar(20) not null, created_by varchar(80) not null, created_role varchar(20),
 created_at timestamptz not null
);
insert into document_task_directory select id,space,kind,status,created_by,created_role,created_at from document_task;
create function audit_sync_document_task() returns trigger language plpgsql security definer set search_path=public,pg_temp as $$
begin
 insert into document_task_directory values(new.id,new.space,new.kind,new.status,new.created_by,new.created_role,new.created_at)
  on conflict(id) do update set space=excluded.space,status=excluded.status;
 return new;
end $$;
create trigger document_task_directory_sync after insert or update on document_task
 for each row execute function audit_sync_document_task();

-- Scheduling only exposes queue identities, never file content or rates.
create function audit_document_queue() returns table(id uuid,space varchar,kind varchar,created_by varchar,created_role varchar)
 language sql security definer set search_path=public,pg_temp as $$
  select id,space,kind,created_by,created_role from document_task_directory d
   where status='QUEUED' order by created_at,id limit 20
$$;
create function audit_document_backlog() returns integer language sql security definer
 set search_path=public,pg_temp as $$
  select count(*)::int from document_task_directory where status in ('QUEUED','RUNNING')
$$;
create function audit_recover_document_tasks(force boolean) returns integer language plpgsql
 security definer set search_path=public,pg_temp as $$
declare recovered integer;
begin
 update document_task set status='CANCELLED',finished_at=now(),cancelled_at=now(),cancelled_by='system'
  where status='RUNNING' and cancel_requested;
 update document_task set status='QUEUED',started_at=null,lease_owner=null,lease_expires_at=null
  where status='RUNNING' and not cancel_requested and (force or lease_expires_at is null or lease_expires_at<now());
 get diagnostics recovered=row_count;
 return recovered;
end $$;
-- Used only when the uploader's membership was revoked while the task was queued;
-- no tenant scope can be opened for that account any more.
create function audit_cancel_document_task(task uuid,reason varchar) returns boolean language plpgsql
 security definer set search_path=public,pg_temp as $$
declare changed integer;
begin
 update document_task set status='CANCELLED',finished_at=now(),cancelled_at=now(),cancelled_by='system',
  diagnostic=left(coalesce(reason,'AUTHORIZATION_REVOKED'),80)
  where id=task and status in ('QUEUED','RUNNING');
 get diagnostics changed=row_count;
 return changed=1;
end $$;
revoke all on function audit_document_queue(),audit_document_backlog(),audit_recover_document_tasks(boolean),
 audit_cancel_document_task(uuid,varchar) from public;

alter table document_task enable row level security;
alter table document_task force row level security;
create policy tenant_boundary on document_task using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create table tariff_candidate_block(
 space varchar(100) not null, candidate_id uuid not null,
 block_number int not null check(block_number between 1 and 500),
 kind varchar(12) not null check(kind in ('PARAGRAPH','TABLE_CELL','IMAGE')),
 label text not null, text_content text not null,
 anchors jsonb not null check(jsonb_typeof(anchors)='array'),
 image bytea, width int, height int,
 primary key(space,candidate_id,block_number),
 foreign key(space,candidate_id) references tariff_candidate(space,id),
 check((image is null)=(width is null)),
 check((image is null)=(height is null)),
 check(width is null or (width>0 and height>0 and width::bigint*height<=12000000))
);
alter table tariff_candidate_block enable row level security;
alter table tariff_candidate_block force row level security;
create policy tenant_boundary on tariff_candidate_block using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
create trigger candidate_block_immutable before update or delete on tariff_candidate_block
 for each row execute function audit_reject_source_mutation();

alter table tariff_field_review add column source_kind varchar(10) not null default 'PDF'
 check(source_kind in ('PDF','DOCX'));

create function audit_document_task_guard() returns trigger language plpgsql as $$
begin
 if tg_op='INSERT' then return new; end if;
 if old.status in ('READY','FAILED','CANCELLED') and new.status is distinct from old.status then
  raise check_violation using message='已结束的文档任务不可改写';
 end if;
 if old.status='READY' and (new.candidate_id is distinct from old.candidate_id
  or new.progress_done is distinct from old.progress_done) then
  raise check_violation using message='已完成的文档任务结果不可覆盖';
 end if;
 return new;
end $$;
create trigger document_task_guard before update on document_task
 for each row execute function audit_document_task_guard();
