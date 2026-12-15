-- D01: complete contract parameters, draft revisions, review workflow and withdrawal.
-- Existing rows keep their compatibility semantics: rows already published stay
-- PUBLISHED and remain readable for historical shipment dates.
-- The previous guard treats any new column as a content change; remove it while
-- legacy rows receive their compatibility status, then install the new guard.
drop trigger tariff_review_guard on tariff_version;
alter table tariff_version add column status varchar(20) not null default 'DRAFT';
alter table tariff_version add column revision_no integer not null default 1;
alter table tariff_version add column supersedes_id uuid;
alter table tariff_version add column route varchar(10) not null default 'CN-US';
alter table tariff_version add column service varchar(30) not null default 'STANDARD_PARCEL';
alter table tariff_version add column currency varchar(3) not null default 'CNY';
alter table tariff_version add column submitted_by varchar(80);
alter table tariff_version add column submitted_at timestamptz;
alter table tariff_version add column reviewed_by varchar(80);
alter table tariff_version add column reviewed_at timestamptz;
alter table tariff_version add column returned_by varchar(80);
alter table tariff_version add column returned_at timestamptz;
alter table tariff_version add column return_reason text;
alter table tariff_version add column withdrawn_by varchar(80);
alter table tariff_version add column withdrawn_at timestamptz;
update tariff_version set status='PUBLISHED' where published_at is not null;
-- Legacy parameter documents predate explicit route/service/currency; they are
-- mapped to the only scope this application supports, never re-derived per row.
alter table tariff_version add constraint tariff_version_status_check check(status in ('DRAFT','IN_REVIEW','RETURNED','PUBLISHED','WITHDRAWN','REVISED'));
alter table tariff_version add constraint tariff_version_publish_check check((published_at is not null)=(status in ('PUBLISHED','WITHDRAWN')));
alter table tariff_version add constraint tariff_version_revision_check check(revision_no>0);
alter table tariff_version add constraint tariff_version_route_check check(route='CN-US');
alter table tariff_version add constraint tariff_version_service_check check(service='STANDARD_PARCEL');
alter table tariff_version add constraint tariff_version_currency_check check(currency='CNY');
alter table tariff_version add constraint tariff_version_supersedes_fk foreign key(space,supersedes_id) references tariff_version(space,id);
create index tariff_status_period on tariff_version(space,carrier,contract,route,service,status,start_date,end_date);

-- The reviewed field list grows from 11 to the complete charge schema.
-- Existing 11-field reviews stay valid historical evidence.
alter table tariff_field_review drop constraint tariff_field_review_items_check;
alter table tariff_field_review add constraint tariff_field_review_items_check
 check(jsonb_typeof(items)='array' and jsonb_array_length(items) in (11,21));

create or replace function audit_tariff_review_guard() returns trigger language plpgsql as $$
declare lifecycle text[]:=array['status','revision_no','supersedes_id','submitted_by','submitted_at',
 'reviewed_by','reviewed_at','returned_by','returned_at','return_reason','withdrawn_by','withdrawn_at',
 'published_at','published_by'];
begin
 if tg_op='INSERT' then
  new.evidence_required := exists(select 1 from tariff_candidate c where c.space=new.space and c.id=new.candidate_id and c.parse_status='READY');
  return new;
 end if;
 if (old.evidence_required or old.published_at is not null) and
    ((to_jsonb(old)-lifecycle) is distinct from (to_jsonb(new)-lifecycle)) then
   raise check_violation using message='合同内容已固定，请创建新草稿并重新复核';
 end if;
 if old.published_at is not null and (new.published_at is distinct from old.published_at or new.published_by is distinct from old.published_by) then
  raise check_violation using message='已发布合同不可覆盖';
 end if;
 if new.status is distinct from old.status and not (
  (old.status='DRAFT' and new.status in ('IN_REVIEW','REVISED'))
  or (old.status='RETURNED' and new.status in ('IN_REVIEW','REVISED'))
  or (old.status='IN_REVIEW' and new.status in ('RETURNED','PUBLISHED'))
  or (old.status='PUBLISHED' and new.status='WITHDRAWN')) then
  raise check_violation using message='不允许的合同状态变更';
 end if;
 if new.status='PUBLISHED' and old.status is distinct from 'PUBLISHED' then
  if new.published_at is null then raise check_violation using message='发布缺少发布时间'; end if;
  if new.submitted_by is null or new.reviewed_by is null then
   raise check_violation using message='请先送审并完成复核后再发布';
  end if;
  if new.evidence_required and not exists(
   select 1 from tariff_field_review r join tariff_candidate c on c.space=r.space and c.id=r.candidate_id
   where r.space=new.space and r.version_id=new.id and r.candidate_id=new.candidate_id
    and r.terms_snapshot=new.terms and r.source_hash=c.source_hash) then
   raise check_violation using message='请先完成当前合同全部字段的证据复核';
  end if;
 end if;
 return new;
end $$;
create trigger tariff_review_guard before insert or update on tariff_version for each row execute function audit_tariff_review_guard();
