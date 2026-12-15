-- Derived page images and local anchors. Original content remains in source_document.
alter table tariff_candidate add column parse_status varchar(20) not null default 'LEGACY'
 check(parse_status in ('LEGACY','READY','FAILED'));
alter table tariff_candidate add column parse_diagnostic varchar(80) not null default '';
alter table tariff_candidate add column parse_metrics jsonb not null default '{}';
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
create policy tenant_boundary on tariff_candidate_page using(space=nullif(current_setting('audit.tenant',true),'')) with check(space=nullif(current_setting('audit.tenant',true),''));
create trigger candidate_page_immutable before update or delete on tariff_candidate_page for each row execute function audit_reject_source_mutation();
create trigger candidate_parse_immutable before update of parse_status,parse_diagnostic,parse_metrics on tariff_candidate for each row
 when(old.parse_status is distinct from new.parse_status or old.parse_diagnostic is distinct from new.parse_diagnostic or old.parse_metrics is distinct from new.parse_metrics)
 execute function audit_reject_source_mutation();
create function audit_candidate_usable() returns trigger language plpgsql as $$
begin
 if new.candidate_id is not null and exists(select 1 from tariff_candidate where space=new.space and id=new.candidate_id and parse_status='FAILED') then
  raise check_violation using message='解析失败的原件不能生成有效费率草稿';
 end if;
 return new;
end $$;
create trigger candidate_usable before insert or update of candidate_id on tariff_version for each row execute function audit_candidate_usable();
