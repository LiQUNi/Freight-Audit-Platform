-- V3 document 域初始迁移（document-service 独立 Flyway 历史，从 V1 起）。
-- 表名与过渡单体保持一致，便于按迁移方案逐表复制与核对；不复制其他域的表、
-- 跨域外键或对 audit/dispute 业务表的引用。跨域引用以契约校验替代（见 data-ownership §5）。

-- 1. 不可变提取事实 ---------------------------------------------------------
create table extraction(
 id uuid primary key, space varchar(100) not null, actor varchar(80) not null,
 filename text not null, sha256 varchar(64) not null,
 raw_bytes bytea not null, raw_text text not null, masked_text text not null,
 body jsonb, status varchar(30) not null, error text,
 created_at timestamptz not null default now(), unique(space,id)
);
alter table extraction enable row level security;
alter table extraction force row level security;
create policy tenant_boundary on extraction using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- 2. 原始候选（document 只保存原件解析与证据；人工复核字段归 audit） ---------
create table tariff_candidate(
 id uuid primary key, space varchar(100) not null, actor varchar(80) not null,
 source_hash char(64) not null, masked_source text not null, prediction jsonb not null,
 model text not null, prompt_version text not null, created_at timestamptz not null default now(),
 source_filename text, source_bytes bytea,
 parse_status varchar(20) not null default 'LEGACY' check(parse_status in ('LEGACY','READY','FAILED')),
 parse_diagnostic varchar(80) not null default '',
 parse_metrics jsonb not null default '{}' check(jsonb_typeof(parse_metrics)='object'),
 source_kind varchar(10) not null default 'PDF' check(source_kind in ('PDF','DOCX','IMAGE')),
 purpose varchar(10) not null default 'CONTRACT' check(purpose in ('CONTRACT','BILL')),
 unique(space,id)
);
alter table tariff_candidate enable row level security;
alter table tariff_candidate force row level security;
create policy tenant_boundary on tariff_candidate using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create table tariff_candidate_page(
 space varchar(100) not null,candidate_id uuid not null,page_number int not null check(page_number between 1 and 30),
 width int not null check(width>0),height int not null check(height>0),
 method varchar(8) not null check(method in ('TEXT','OCR')),text_content text not null,
 anchors jsonb not null check(jsonb_typeof(anchors)='array'),image bytea not null,
 primary key(space,candidate_id,page_number),
 foreign key(space,candidate_id) references tariff_candidate(space,id),
 check(width::bigint*height<=12000000)
);
alter table tariff_candidate_page enable row level security;
alter table tariff_candidate_page force row level security;
create policy tenant_boundary on tariff_candidate_page using(space=nullif(current_setting('audit.tenant',true),''))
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

-- 3. 原件（默认保留 PostgreSQL 二进制；对象存储需独立决策） -------------------
create table source_document(
 id uuid primary key, space varchar(100) not null,
 kind varchar(20) not null check(kind in ('CONTRACT','RATE_ATTACHMENT','INVOICE','WAREHOUSE')),
 sha256 char(64) not null check(sha256 ~ '^[0-9a-f]{64}$'),
 media_type varchar(100) not null, filename text not null,
 byte_size bigint not null check(byte_size>=0), uploaded_by varchar(80) not null,
 content bytea, extraction_id uuid, candidate_id uuid,
 created_at timestamptz not null default now(), unique(space,id),
 check(num_nonnulls(content,extraction_id,candidate_id)=1),
 check(content is null or octet_length(content)=byte_size),
 foreign key(space,extraction_id) references extraction(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id)
);
create index source_document_hash on source_document(space,kind,sha256);
create unique index source_document_new_identity on source_document(space,kind,sha256) where content is not null;
alter table source_document enable row level security;
alter table source_document force row level security;
create policy tenant_boundary on source_document using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create function reject_source_mutation() returns trigger language plpgsql as $$
begin
 raise check_violation using message='原始单据不可覆盖或删除，请创建新修订';
end $$;
create trigger source_document_immutable before update or delete on source_document
 for each row execute function reject_source_mutation();
create trigger extraction_bytes_immutable before update of raw_bytes,raw_text,sha256 on extraction for each row
 when(old.raw_bytes is distinct from new.raw_bytes or old.raw_text is distinct from new.raw_text or old.sha256 is distinct from new.sha256)
 execute function reject_source_mutation();
create trigger candidate_bytes_immutable before update of source_bytes,source_hash on tariff_candidate for each row
 when(old.source_bytes is distinct from new.source_bytes or old.source_hash is distinct from new.source_hash)
 execute function reject_source_mutation();
create trigger candidate_page_immutable before update or delete on tariff_candidate_page
 for each row execute function reject_source_mutation();
create trigger candidate_block_immutable before update or delete on tariff_candidate_block
 for each row execute function reject_source_mutation();
create trigger candidate_parse_immutable before update of parse_status,parse_diagnostic,parse_metrics on tariff_candidate for each row
 when(old.parse_status is distinct from new.parse_status or old.parse_diagnostic is distinct from new.parse_diagnostic
   or old.parse_metrics is distinct from new.parse_metrics)
 execute function reject_source_mutation();

-- 4. 受理与解析任务 ---------------------------------------------------------
create table document_task(
 space varchar(100) not null,
 id uuid not null,
 kind varchar(20) not null check(kind in ('CONTRACT_PDF','CONTRACT_DOCX','CONTRACT_IMAGE','BILL_PDF','BILL_IMAGE')),
 status varchar(20) not null default 'QUEUED'
  check(status in ('QUEUED','RUNNING','READY','FAILED','CANCELLED')),
 sha256 char(64) not null check(sha256 ~ '^[0-9a-f]{64}$'),
 filename text not null, media_type varchar(100) not null,
 byte_size bigint not null check(byte_size between 1 and 52428800),
 source_document_id uuid not null,
 candidate_id uuid,
 progress_done int not null default 0 check(progress_done>=0),
 progress_total int not null default 0 check(progress_total between 0 and 500),
 diagnostic varchar(80) not null default '',
 metrics jsonb not null default '{}' check(jsonb_typeof(metrics)='object'),
 attempts int not null default 0 check(attempts>=0),
 created_by varchar(80) not null,
 created_role varchar(20),
 created_at timestamptz not null default now(),
 started_at timestamptz, finished_at timestamptz,
 lease_owner varchar(120), lease_expires_at timestamptz,
 cancel_requested boolean not null default false,
 cancelled_by varchar(80), cancelled_at timestamptz,
 context jsonb not null default '{}' check(jsonb_typeof(context)='object'),
 -- 拆分后新增：解析成功与下游候选可见不再是同一事务，交接状态单独表达。
 handoff_status varchar(12) not null default 'PENDING' check(handoff_status in ('PENDING','DELIVERED','FAILED')),
 handoff_attempts int not null default 0 check(handoff_attempts>=0),
 handoff_error varchar(200) not null default '',
 primary key(space,id),
 foreign key(space,source_document_id) references source_document(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id)
);
create index document_task_recent on document_task(space,created_at desc);
create unique index document_task_receipt on document_task(space,kind,sha256)
 where status in ('QUEUED','RUNNING','READY');
create index document_task_handoff on document_task(handoff_status,created_at) where status='READY';
alter table document_task enable row level security;
alter table document_task force row level security;
create policy tenant_boundary on document_task using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create table document_task_image(
 space varchar(100) not null,task_id uuid not null,
 ordinal int not null check(ordinal between 1 and 10),
 source_document_id uuid not null,
 primary key(space,task_id,ordinal),
 foreign key(space,task_id) references document_task(space,id),
 foreign key(space,source_document_id) references source_document(space,id)
);
alter table document_task_image enable row level security;
alter table document_task_image force row level security;
create policy tenant_boundary on document_task_image using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
create trigger document_task_image_immutable before update or delete on document_task_image
 for each row execute function reject_source_mutation();

create table document_task_directory(
 id uuid primary key, space varchar(100) not null, kind varchar(20) not null,
 status varchar(20) not null, created_by varchar(80) not null, created_role varchar(20),
 created_at timestamptz not null
);
create function sync_document_task() returns trigger language plpgsql security definer set search_path=public,pg_temp as $$
begin
 insert into document_task_directory values(new.id,new.space,new.kind,new.status,new.created_by,new.created_role,new.created_at)
  on conflict(id) do update set space=excluded.space,status=excluded.status;
 return new;
end $$;
create trigger document_task_directory_sync after insert or update on document_task
 for each row execute function sync_document_task();

create function document_queue() returns table(id uuid,space varchar,kind varchar,created_by varchar,created_role varchar)
 language sql security definer set search_path=public,pg_temp as $$
  select id,space,kind,created_by,created_role from document_task_directory d
   where status='QUEUED' order by created_at,id limit 20
$$;
create function document_backlog() returns integer language sql security definer set search_path=public,pg_temp as $$
  select count(*)::int from document_task_directory where status in ('QUEUED','RUNNING')
$$;
-- 只恢复租约已过期的任务；多进程下由数据库条件更新保证只有一个执行者。
create function recover_document_tasks(force boolean) returns integer language plpgsql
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
create function cancel_document_task(task uuid,reason varchar) returns boolean language plpgsql
 security definer set search_path=public,pg_temp as $$
declare changed integer;
begin
 update document_task set status='CANCELLED',finished_at=now(),cancelled_at=now(),cancelled_by='system',
  diagnostic=left(coalesce(reason,'AUTHORIZATION_REVOKED'),80)
  where id=task and status in ('QUEUED','RUNNING');
 get diagnostics changed=row_count;
 return changed=1;
end $$;
create function instance_document_bytes() returns bigint language sql security definer stable
 set search_path=public,pg_temp as $$
  select coalesce(sum(byte_size),0)::bigint from source_document
$$;
create function document_handoff_queue(limit_count int) returns table(id uuid,space varchar)
 language sql security definer set search_path=public,pg_temp as $$
  select id,space from document_task where status='READY' and handoff_status in ('PENDING','FAILED')
   order by finished_at,id limit greatest(1,least(limit_count,50))
$$;
revoke all on function document_queue(),document_backlog(),recover_document_tasks(boolean),
 cancel_document_task(uuid,varchar),instance_document_bytes(),document_handoff_queue(int) from public;

-- 已完成任务的解析结果不可覆盖；交接状态可推进但不改变解析事实。
create function document_task_guard() returns trigger language plpgsql as $$
begin
 if tg_op='INSERT' then return new; end if;
 if old.status in ('READY','FAILED','CANCELLED') and new.status is distinct from old.status then
  raise check_violation using message='已结束的文档任务不可改写';
 end if;
 if old.status='READY' and (new.candidate_id is distinct from old.candidate_id
  or new.progress_done is distinct from old.progress_done or new.metrics is distinct from old.metrics) then
  raise check_violation using message='已完成的文档任务结果不可覆盖';
 end if;
 return new;
end $$;
create trigger document_task_guard before update on document_task
 for each row execute function document_task_guard();

-- 5. 费率附件原始行（映射确认归 audit，不在本库） ----------------------------
create table tariff_rate_attachment(
 space varchar(100) not null,id uuid not null,
 version_id uuid not null,
 source_document_id uuid not null,
 sha256 char(64) not null,filename varchar(180) not null,
 byte_size bigint not null check(byte_size between 1 and 20971520),
 sheets jsonb not null default '[]' check(jsonb_typeof(sheets)='array'),
 row_count integer not null default 0 check(row_count between 0 and 100000),
 diagnostic varchar(200) not null default 'INCOMPLETE',
 uploaded_by varchar(80) not null,created_at timestamptz not null default now(),
 primary key(space,id),
 foreign key(space,source_document_id) references source_document(space,id)
);
create unique index tariff_rate_attachment_content on tariff_rate_attachment(space,version_id,sha256) where diagnostic='';
alter table tariff_rate_attachment enable row level security;
alter table tariff_rate_attachment force row level security;
create policy tenant_boundary on tariff_rate_attachment using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
create function rate_attachment_guard() returns trigger language plpgsql as $$
begin
 if tg_op='DELETE' then raise check_violation using message='费率附件不可删除'; end if;
 if (to_jsonb(old)-'sheets'-'row_count'-'diagnostic') is distinct from (to_jsonb(new)-'sheets'-'row_count'-'diagnostic') then
  raise check_violation using message='费率附件原件信息不可改写';
 end if;
 if old.diagnostic<>'INCOMPLETE' and old.diagnostic is distinct from new.diagnostic then
  raise check_violation using message='费率附件解析结果不可改写';
 end if;
 if old.diagnostic='' and (old.sheets is distinct from new.sheets or old.row_count<>new.row_count) then
  raise check_violation using message='已完成的费率附件不可改写';
 end if;
 return new;
end $$;
create trigger tariff_rate_attachment_guard before update or delete on tariff_rate_attachment
 for each row execute function rate_attachment_guard();

create table tariff_rate_row(
 space varchar(100) not null, attachment_id uuid not null,
 sheet_index integer not null check(sheet_index between 1 and 10),
 row_no integer not null check(row_no between 1 and 1000000),
 cells jsonb not null default '[]' check(jsonb_typeof(cells)='array'),
 primary key(space,attachment_id,sheet_index,row_no),
 foreign key(space,attachment_id) references tariff_rate_attachment(space,id)
);
alter table tariff_rate_row enable row level security;
alter table tariff_rate_row force row level security;
create policy tenant_boundary on tariff_rate_row using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
create trigger tariff_rate_row_immutable before update or delete on tariff_rate_row
 for each row execute function reject_source_mutation();

-- 6. 账单候选信封（人工录入行/确认归 audit） ---------------------------------
create table bill_candidate(
 space varchar(100) not null,id uuid not null,
 task_id uuid not null,candidate_id uuid not null,source_document_id uuid not null,
 source_kind varchar(10) not null check(source_kind in ('PDF','IMAGE')),
 filled_by varchar(80) not null,filled_at timestamptz not null default now(),
 primary key(space,id),unique(space,task_id),unique(space,candidate_id),
 foreign key(space,task_id) references document_task(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id),
 foreign key(space,source_document_id) references source_document(space,id)
);
alter table bill_candidate enable row level security;
alter table bill_candidate force row level security;
create policy tenant_boundary on bill_candidate using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- 7. 本地技术表：事件、outbox/inbox、信封 nonce、配额控制标记 ----------------
create table audit_event(
 id bigserial primary key, actor varchar(80) not null, action varchar(50) not null,
 resource_id varchar(160) not null, detail jsonb not null, space varchar(100) not null,
 created_at timestamptz not null default now()
);
alter table audit_event enable row level security;
alter table audit_event force row level security;
create policy tenant_boundary on audit_event using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));
create index audit_event_resource on audit_event(space,resource_id,id);

create table document_outbox(
 id bigserial primary key, event_id uuid not null unique, space varchar(100) not null,
 event_type varchar(40) not null, aggregate_id uuid not null, aggregate_version int not null,
 payload jsonb not null check(jsonb_typeof(payload)='object'),
 created_at timestamptz not null default now(), published_at timestamptz,
 attempts int not null default 0 check(attempts>=0), last_error varchar(200) not null default ''
);
create index document_outbox_pending on document_outbox(created_at) where published_at is null;
alter table document_outbox enable row level security;
alter table document_outbox force row level security;
create policy tenant_boundary on document_outbox using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create table document_inbox(
 event_id uuid primary key, consumer varchar(40) not null, space varchar(100) not null,
 payload_digest char(64) not null, received_at timestamptz not null default now()
);
alter table document_inbox enable row level security;
alter table document_inbox force row level security;
create policy tenant_boundary on document_inbox using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- 请求信封 nonce：仅在有效期内拒绝重放；不保存用户资料。校验发生在租户上下文建立之前，
-- 因此本表不做租户行级隔离，只保存 nonce 与调用方服务名。
create table identity_envelope_nonce(
 nonce varchar(80) primary key, caller_service varchar(40) not null,
 received_at timestamptz not null default now()
);
create index identity_envelope_nonce_received on identity_envelope_nonce(received_at);

-- 共享模型配额控制标记：02 起唯一计数权威随模型调用点归 document。迁移不得重置 epoch。
create table audit_quota_day(
 day date primary key,
 epoch text not null check (length(epoch) between 16 and 64),
 created_at timestamptz not null default now()
);
alter table audit_quota_day enable row level security;
alter table audit_quota_day force row level security;
create policy quota_day_control on audit_quota_day for all using (true) with check (true);
