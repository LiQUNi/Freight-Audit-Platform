-- D08: XLSX rate attachments bound to one contract version. The workbook is an
-- immutable original (source_document kind RATE_ATTACHMENT); the parsed rows and
-- the human-confirmed cell mappings are stored separately so a reviewer can trace
-- every published rate parameter back to a sheet, row and column.
create table tariff_rate_attachment(
 space varchar(100) not null,id uuid not null,version_id uuid not null,
 source_document_id uuid not null,
 sha256 char(64) not null,filename varchar(180) not null,
 byte_size bigint not null check(byte_size between 1 and 20971520),
 sheets jsonb not null default '[]' check(jsonb_typeof(sheets)='array'),
 row_count integer not null default 0 check(row_count between 0 and 100000),
 -- '' means the workbook parsed completely. 'INCOMPLETE' is only used while the
 -- rows are being written in batches; a reason such as FORMULA_CELL means the
 -- original was rejected and can never be mapped.
 diagnostic varchar(200) not null default 'INCOMPLETE',
 uploaded_by varchar(80) not null,created_at timestamptz not null default now(),
 primary key(space,id),
 foreign key(space,version_id) references tariff_version(space,id),
 foreign key(space,source_document_id) references source_document(space,id)
);
-- Only a fully parsed workbook is deduplicated; a rejected upload must not stop
-- the corrected workbook from being received.
create unique index tariff_rate_attachment_content on tariff_rate_attachment(space,version_id,sha256) where diagnostic='';
alter table tariff_rate_attachment enable row level security;
alter table tariff_rate_attachment force row level security;
create policy tenant_boundary on tariff_rate_attachment using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- The header may only advance from INCOMPLETE to a final diagnostic while the
-- contract is still editable; a completed attachment freezes its sheets/row count.
create function audit_rate_attachment_guard() returns trigger language plpgsql as $$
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
 for each row execute function audit_rate_attachment_guard();

create table tariff_rate_row(
 space varchar(100) not null,attachment_id uuid not null,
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
 for each row execute function audit_reject_source_mutation();

-- One confirmed mapping per field and attachment. value_text keeps the interpreted
-- integer (cents, grams, divisor or basis points), raw_text keeps the cell as read.
create table tariff_rate_mapping(
 space varchar(100) not null,attachment_id uuid not null,
 field varchar(20) not null check(field in ('divisor','firstGrams','firstCents','stepGrams','stepCents','remoteFeeCents','peakBps')),
 sheet_index integer not null check(sheet_index between 1 and 10),
 row_no integer not null check(row_no between 1 and 1000000),
 col_no integer not null check(col_no between 1 and 32),
 raw_text varchar(500) not null,value_text varchar(40) not null,
 confirmed_by varchar(80) not null,created_at timestamptz not null default now(),
 primary key(space,attachment_id,field),
 foreign key(space,attachment_id,sheet_index,row_no)
  references tariff_rate_row(space,attachment_id,sheet_index,row_no)
);
alter table tariff_rate_mapping enable row level security;
alter table tariff_rate_mapping force row level security;
create policy tenant_boundary on tariff_rate_mapping using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create function audit_rate_mapping_guard() returns trigger language plpgsql as $$
declare editable boolean;
begin
 select v.status in ('DRAFT','RETURNED','IN_REVIEW') into editable
  from tariff_rate_attachment a join tariff_version v on v.space=a.space and v.id=a.version_id
  where a.space=case when tg_op='DELETE' then old.space else new.space end
    and a.id=case when tg_op='DELETE' then old.attachment_id else new.attachment_id end;
 if editable is not true then raise check_violation using message='合同已发布或撤回，费率映射不可改写'; end if;
 return case when tg_op='DELETE' then old else new end;
end $$;
create trigger tariff_rate_mapping_guard before insert or update or delete on tariff_rate_mapping
 for each row execute function audit_rate_mapping_guard();
