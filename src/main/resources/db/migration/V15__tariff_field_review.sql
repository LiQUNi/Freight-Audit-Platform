-- Existing versions retain their compatibility status. New parsed PDF drafts
-- require an immutable field review before publication.
alter table tariff_version add column evidence_required boolean not null default false;
create table tariff_field_review(
 id uuid primary key,space varchar(100) not null,version_id uuid not null,candidate_id uuid not null,
 terms_snapshot jsonb not null,source_hash char(64) not null,
 items jsonb not null check(jsonb_typeof(items)='array' and jsonb_array_length(items)=11),
 reviewer varchar(80) not null,created_at timestamptz not null default now(),
 foreign key(space,version_id) references tariff_version(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id)
);
create index tariff_review_version on tariff_field_review(space,version_id,created_at desc);
alter table tariff_field_review enable row level security;
alter table tariff_field_review force row level security;
create policy tenant_boundary on tariff_field_review using(space=nullif(current_setting('audit.tenant',true),'')) with check(space=nullif(current_setting('audit.tenant',true),''));
create trigger tariff_review_immutable before update or delete on tariff_field_review for each row execute function audit_reject_source_mutation();

create function audit_tariff_review_guard() returns trigger language plpgsql as $$
begin
 if tg_op='INSERT' then
  new.evidence_required := exists(select 1 from tariff_candidate c where c.space=new.space and c.id=new.candidate_id and c.parse_status='READY');
 else
  if new.evidence_required is distinct from old.evidence_required or
   ((old.evidence_required or old.published_at is not null) and
    (to_jsonb(old)-'published_at'-'published_by') is distinct from (to_jsonb(new)-'published_at'-'published_by')) then
   raise check_violation using message='合同内容已固定，请创建新草稿并重新复核';
  end if;
  if old.published_at is not null and (new.published_at is distinct from old.published_at or new.published_by is distinct from old.published_by) then
   raise check_violation using message='已发布合同不可覆盖';
  end if;
 end if;
 if new.evidence_required and new.published_at is not null and not exists(
  select 1 from tariff_field_review r join tariff_candidate c on c.space=r.space and c.id=r.candidate_id
  where r.space=new.space and r.version_id=new.id and r.candidate_id=new.candidate_id
   and r.terms_snapshot=new.terms and r.source_hash=c.source_hash
 ) then
  raise check_violation using message='请先完成当前合同全部字段的证据复核';
 end if;
 return new;
end $$;
create trigger tariff_review_guard before insert or update on tariff_version for each row execute function audit_tariff_review_guard();
