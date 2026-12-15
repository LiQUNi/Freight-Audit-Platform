alter table extraction add unique(space,id);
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
 foreign key(space,candidate_id) references tariff_candidate(space,id),
 unique(space,extraction_id),unique(space,candidate_id)
);
create index source_document_hash on source_document(space,kind,sha256);
create unique index source_document_new_identity on source_document(space,kind,sha256) where content is not null;

-- Temporarily remove FORCE for the migration owner, preserving runtime policies.
-- The migration is atomic and ends with FORCE restored.
alter table extraction no force row level security;
alter table tariff_candidate no force row level security;
alter table dispute_case no force row level security;
alter table carrier_decision no force row level security;
insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,extraction_id,created_at)
 select gen_random_uuid(),space,'INVOICE',encode(sha256(raw_bytes),'hex'),'application/octet-stream',filename,octet_length(raw_bytes),actor,id,created_at from extraction;
insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,candidate_id,created_at)
 select gen_random_uuid(),space,'CONTRACT',encode(sha256(source_bytes),'hex'),'application/pdf',coalesce(source_filename,'contract.pdf'),octet_length(source_bytes),actor,id,created_at
 from tariff_candidate where source_bytes is not null;

create table legacy_case_mapping(
 space varchar(100) not null,case_id uuid not null,
 source varchar(10) not null default 'LEGACY' check(source='LEGACY'),
 original_status varchar(30) not null,original_version bigint not null,
 initial_state varchar(30) not null check(initial_state in ('PENDING_REVIEW','REGISTERED','IN_PROGRESS')),
 needs_evidence boolean not null default true,
 migrated_at timestamptz not null default now(),primary key(space,case_id),
 foreign key(space,case_id) references dispute_case(space,id)
);
create function audit_backfill_legacy_cases() returns integer language plpgsql as $$
declare inserted integer;
begin
 insert into legacy_case_mapping(space,case_id,original_status,original_version,initial_state)
 select c.space,c.id,c.status,c.version,
  case when c.status='PENDING_REVIEW' then 'PENDING_REVIEW'
       when c.status='DISPUTE_SENT' and d.case_id is not null then 'IN_PROGRESS'
       when c.status='DISPUTE_SENT' then 'REGISTERED' else 'UNKNOWN' end
 from dispute_case c left join carrier_decision d on d.space=c.space and d.case_id=c.id
 on conflict(space,case_id) do nothing;
 get diagnostics inserted=row_count;
 return inserted;
end $$;
select audit_backfill_legacy_cases();
revoke all on function audit_backfill_legacy_cases() from public;
alter table extraction force row level security;
alter table tariff_candidate force row level security;
alter table dispute_case force row level security;
alter table carrier_decision force row level security;

create function audit_capture_legacy_source() returns trigger language plpgsql as $$
begin
 if tg_table_name='extraction' then
  insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,extraction_id,created_at)
   values(gen_random_uuid(),new.space,'INVOICE',encode(sha256(new.raw_bytes),'hex'),'application/octet-stream',new.filename,octet_length(new.raw_bytes),new.actor,new.id,new.created_at);
 elsif new.source_bytes is not null then
  insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,candidate_id,created_at)
   values(gen_random_uuid(),new.space,'CONTRACT',encode(sha256(new.source_bytes),'hex'),'application/pdf',coalesce(new.source_filename,'contract.pdf'),octet_length(new.source_bytes),new.actor,new.id,new.created_at);
 end if;
 return new;
end $$;
create trigger extraction_source after insert on extraction for each row execute function audit_capture_legacy_source();
create trigger candidate_source after insert on tariff_candidate for each row execute function audit_capture_legacy_source();
create function audit_reject_source_mutation() returns trigger language plpgsql as $$
begin
 raise check_violation using message='原始单据不可覆盖或删除，请创建新修订';
end $$;
create trigger source_document_immutable before update or delete on source_document for each row execute function audit_reject_source_mutation();
create trigger extraction_bytes_immutable before update of raw_bytes,raw_text,sha256 on extraction for each row
 when(old.raw_bytes is distinct from new.raw_bytes or old.raw_text is distinct from new.raw_text or old.sha256 is distinct from new.sha256) execute function audit_reject_source_mutation();
create trigger candidate_bytes_immutable before update of source_bytes,source_hash on tariff_candidate for each row
 when(old.source_bytes is distinct from new.source_bytes or old.source_hash is distinct from new.source_hash) execute function audit_reject_source_mutation();
alter table source_document enable row level security;
alter table source_document force row level security;
create policy tenant_boundary on source_document using(space=nullif(current_setting('audit.tenant',true),'')) with check(space=nullif(current_setting('audit.tenant',true),''));
alter table legacy_case_mapping enable row level security;
alter table legacy_case_mapping force row level security;
create policy tenant_boundary on legacy_case_mapping using(space=nullif(current_setting('audit.tenant',true),'')) with check(space=nullif(current_setting('audit.tenant',true),''));
