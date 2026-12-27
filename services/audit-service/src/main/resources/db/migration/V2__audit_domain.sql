-- V3-04-C：audit 业务模式。由宿主 V1～V37 迁移中属于 audit 的表/函数/触发器合并裁剪而来：
-- 1) 不建 document/dispute/identity 表，也不引用它们的安全定义函数；
-- 2) 跨域外键删除后改“受控引用 + 本地不可变快照”（source_document_id/source_digest、
--    candidate_id + tariff_candidate_ref、bill_review 的 candidate/task 引用）；
-- 3) candidate_usable / bill_line_guard 改为只读本库快照；
-- 4) audit_alert 补齐 FORCE RLS；audit_event 为 audit 本地事件表；
-- 5) V35 源事实守卫整组随 audit，语义与宿主一致（P0206/P0207、行锁 + 资源键）。
-- V1 已建 audit_run/charge_line/charge_revision/charge_assessment/charge_adjustment/
-- source_claim_guard/audit_event 的最小协议列；本迁移只扩展，不重写 V1。

/* ---------- 1. 租户目录与数据集 ---------- */
create table dataset(
  id uuid primary key, name varchar(200) not null, kind varchar(30) not null,
  sha256 varchar(64) not null, body jsonb not null, created_by varchar(80) not null,
  created_at timestamptz not null default now(), space varchar(100) not null,
  scheduled boolean not null default false,
  unique(space,kind,sha256), unique(space,id)
);
create index dataset_space_recent on dataset(space,created_at desc);

create table carrier(
  space varchar(100) not null, code varchar(80) not null, name varchar(120) not null,
  primary key(space,code)
);

/* ---------- 2. 正式合同与费率复核（audit 唯一写者） ---------- */
create table tariff_version(
  id uuid primary key, space varchar(100) not null, carrier varchar(80) not null,
  contract varchar(80) not null, start_date date not null, end_date date not null,
  divisor integer not null check(divisor>0), terms jsonb not null,
  author varchar(80) not null, published_by varchar(80), published_at timestamptz,
  candidate_id uuid,
  status varchar(20) not null default 'DRAFT',
  revision_no integer not null default 1,
  supersedes_id uuid,
  route varchar(10) not null default 'CN-US',
  service varchar(30) not null default 'STANDARD_PARCEL',
  currency varchar(3) not null default 'CNY',
  submitted_by varchar(80), submitted_at timestamptz,
  reviewed_by varchar(80), reviewed_at timestamptz,
  returned_by varchar(80), returned_at timestamptz, return_reason text,
  withdrawn_by varchar(80), withdrawn_at timestamptz,
  evidence_required boolean not null default false,
  check(end_date>=start_date),
  unique(space,id),
  constraint tariff_version_status_check check(status in ('DRAFT','IN_REVIEW','RETURNED','PUBLISHED','WITHDRAWN','REVISED')),
  constraint tariff_version_publish_check check((published_at is not null)=(status in ('PUBLISHED','WITHDRAWN'))),
  constraint tariff_version_revision_check check(revision_no>0),
  constraint tariff_version_route_check check(route='CN-US'),
  constraint tariff_version_service_check check(service='STANDARD_PARCEL'),
  constraint tariff_version_currency_check check(currency='CNY'),
  constraint tariff_version_supersedes_fk foreign key(space,supersedes_id) references tariff_version(space,id)
);
create index tariff_period on tariff_version(space,carrier,contract,start_date,end_date);
create index tariff_status_period on tariff_version(space,carrier,contract,route,service,status,start_date,end_date);

-- 只保存 document 候选的本地只读快照；候选正文/页图/字节归 document。
create table tariff_candidate_ref(
  space varchar(100) not null, id uuid not null,
  purpose varchar(10) not null default 'CONTRACT' check(purpose in ('CONTRACT','BILL')),
  source_kind varchar(10) not null check(source_kind in ('PDF','DOCX','IMAGE','SHEET')),
  parse_status varchar(20) not null check(parse_status in ('LEGACY','READY','FAILED')),
  source_hash char(64) not null check(source_hash ~ '^[0-9a-f]{64}$'),
  extraction_version varchar(80) not null default '',
  received_at timestamptz not null default now(), updated_at timestamptz not null default now(),
  primary key(space,id)
);

create table tariff_field_review(
  id uuid primary key, space varchar(100) not null, version_id uuid not null, candidate_id uuid not null,
  terms_snapshot jsonb not null, source_hash char(64) not null,
  source_kind varchar(10) not null default 'PDF' check(source_kind in ('PDF','DOCX','IMAGE')),
  items jsonb not null check(jsonb_typeof(items)='array' and jsonb_array_length(items) in (11,21)),
  reviewer varchar(80) not null, created_at timestamptz not null default now(),
  unique(space,id),
  foreign key(space,version_id) references tariff_version(space,id)
);
create index tariff_review_version on tariff_field_review(space,version_id,created_at desc);

-- 附件原件/解析行归 document；本表只保存“版本—附件”归属与内容摘要快照。
create table tariff_version_attachment(
  space varchar(100) not null, version_id uuid not null, attachment_id uuid not null,
  content_sha256 char(64) not null,
  created_at timestamptz not null default now(),
  primary key(space,version_id,attachment_id),
  foreign key(space,version_id) references tariff_version(space,id)
);
create unique index tariff_version_attachment_content on tariff_version_attachment(space,version_id,content_sha256);

-- 人工确认的单元格映射（audit 拥有）；行本身归 document，写入时经契约校验。
create table tariff_rate_mapping(
  space varchar(100) not null, attachment_id uuid not null,
  field varchar(20) not null check(field in ('divisor','firstGrams','firstCents','stepGrams','stepCents','remoteFeeCents','peakBps')),
  sheet_index integer not null check(sheet_index between 1 and 10),
  row_no integer not null check(row_no between 1 and 1000000),
  col_no integer not null check(col_no between 1 and 32),
  raw_text varchar(500) not null, value_text varchar(40) not null,
  confirmed_by varchar(80) not null, created_at timestamptz not null default now(),
  primary key(space,attachment_id,field)
);

/* ---------- 3. 输入/交运/账单/收费/调整 ---------- */
create table parcel_input_revision(
  id uuid primary key, space varchar(100) not null, dataset_id uuid not null,
  carrier varchar(80) not null, contract_number varchar(80) not null,
  route varchar(10) not null check(route='CN-US'), service varchar(30) not null check(service='STANDARD_PARCEL'),
  currency varchar(3) not null check(currency='CNY'), origin varchar(10) not null check(origin in ('FILE','LEGACY')),
  status varchar(20) not null default 'DRAFT' check(status in ('DRAFT','PUBLISHED','FAILED')),
  version bigint not null default 0 check(version>=0), created_by varchar(80) not null,
  created_at timestamptz not null default now(), published_at timestamptz,
  unique(space,id), unique(space,dataset_id), foreign key(space,dataset_id) references dataset(space,id),
  check((status='PUBLISHED')=(published_at is not null))
);

/* ---------- 4. run 与已发布结果 ---------- */
alter table audit_run add column dataset_id uuid;
alter table audit_run add column initiated_by varchar(80);
alter table audit_run add column rule_version varchar(40) not null default '';
alter table audit_run add column as_of_date date not null default current_date;
alter table audit_run add column completed_count int not null default 0;
alter table audit_run add column error text;
alter table audit_run add column finished_at timestamptz;
alter table audit_run add column statistics jsonb;
alter table audit_run add column job_execution_id bigint;
alter table audit_run add column input_digest char(64) check(input_digest is null or input_digest ~ '^[0-9a-f]{64}$');
alter table audit_run add column implementation_id varchar(80);
alter table audit_run add column chunk_offset int not null default 0 check(chunk_offset>=0);
alter table audit_run add column total_units int not null default 0 check(total_units>=0);
alter table audit_run add column fencing_token bigint not null default 0 check(fencing_token>=0);
alter table audit_run add column lease_owner varchar(120);
alter table audit_run add column lease_expires_at timestamptz;
alter table audit_run add column cancel_requested boolean not null default false;
alter table audit_run add column cancelled_at timestamptz;
alter table audit_run add column started_at timestamptz;
alter table audit_run add column input_manifest jsonb;
alter table audit_run add column request_actor varchar(80);
alter table audit_run add column request_organization_role varchar(30);
alter table audit_run add column request_kind varchar(30)
  check(request_kind in ('IMPORT','BILL_CONFIRM','RECALCULATE','ADJUST_CONFIRM','ADJUST_REJECT','DUPLICATE_REVIEW','RESUME'));
alter table audit_run add constraint audit_run_manifest_shape check(input_manifest is null or coalesce(
  (jsonb_typeof(input_manifest)='object' and input_manifest->>'version'='1'
   and jsonb_typeof(input_manifest->'resources')='array'
   and input_manifest->>'digest' ~ '^[0-9a-f]{64}$'),false));
alter table audit_run add constraint audit_run_dataset_fk foreign key(space,dataset_id) references dataset(space,id);
alter table audit_run add constraint audit_run_input_fk foreign key(space,input_revision_id) references parcel_input_revision(space,id);
create index run_dataset_idx on audit_run(dataset_id,created_at);
create index audit_run_input on audit_run(space,input_revision_id);
create index audit_run_manifest_resources on audit_run using gin((input_manifest->'resources'))
  where input_revision_id is not null and status in ('QUEUED','RUNNING');
create unique index audit_run_active_input on audit_run(space,input_revision_id)
  where input_revision_id is not null and status in ('QUEUED','RUNNING');

create table audit_run_directory(
  id uuid primary key references audit_run(id) on delete cascade,
  space varchar(100) not null, status varchar(30) not null, job_execution_id bigint
);
create table audit_schedule_directory(
  id uuid primary key references dataset(id) on delete cascade,
  space varchar(100) not null, scheduled boolean not null
);

/* 纯哈希投影：原名 claim_key 归 dispute，这里保留同算法以生成本地指纹列，不读 dispute 数据。 */
create function claim_key(doc jsonb) returns text language sql immutable as $$
  select encode(sha256(convert_to(doc::text,'UTF8')),'hex')
$$;

create table shipment_result(
  run_id uuid not null, space varchar(100) not null, tracking_id varchar(150) not null,
  currency varchar(8) not null, status varchar(50) not null, recoverable numeric(20,2),
  body jsonb not null,
  queue_body jsonb generated always as (body-'evidence') stored,
  claim_fingerprint text generated always as (claim_key(body)) stored,
  queue_invoice text generated always as (
    coalesce(nullif(body#>>'{evidence,primaryInvoice}',''),body#>>'{evidence,billedLines,0,statementId}','')) stored,
  queue_carrier text generated always as (coalesce(body->>'carrier','')) stored,
  queue_channel text generated always as (coalesce(body->>'channel','')) stored,
  queue_date text generated always as (coalesce(body->>'scanDate','')) stored,
  queue_quality_ok boolean generated always as (jsonb_array_length(coalesce(body->'qualityIssues','[]'::jsonb))=0) stored,
  primary key(run_id,tracking_id),
  unique(space,run_id,tracking_id),
  foreign key(space,run_id) references audit_run(space,id)
);
create index result_status_idx on shipment_result(run_id,status);

create table parcel_shipment(
  id uuid primary key, space varchar(100) not null, carrier varchar(80) not null,
  tracking_normalized varchar(120) not null check(tracking_normalized ~ '^[A-Z0-9_-]{1,120}$'),
  unique(space,id), unique(space,carrier,tracking_normalized)
);
create table parcel_shipment_revision(
  id uuid primary key, space varchar(100) not null, input_revision_id uuid not null, shipment_id uuid not null,
  original_tracking text not null,
  tracking_normalized varchar(120) not null check(tracking_normalized ~ '^[A-Z0-9_-]{1,120}$'),
  ship_date date not null,
  scale_grams numeric not null check(scale_grams>0 and scale(scale_grams)<=6),
  length_cm numeric not null check(length_cm>0 and scale(length_cm)<=6),
  width_cm numeric not null check(width_cm>0 and scale(width_cm)<=6),
  height_cm numeric not null check(height_cm>0 and scale(height_cm)<=6),
  mass_unit varchar(4) not null default 'g' check(mass_unit='g'),
  dimension_unit varchar(4) not null default 'cm' check(dimension_unit='cm'),
  remote_authorized boolean not null,
  status varchar(40) not null check(status in ('HANDED_OVER','LABEL_CANCELLED_BEFORE_HANDOVER')),
  source_document_id uuid, source_anchor text, source_digest char(64),
  origin varchar(10) not null check(origin in ('FILE','LEGACY')),
  tariff_version_id uuid,
  unique(space,id), unique(space,input_revision_id,shipment_id),
  foreign key(space,input_revision_id) references parcel_input_revision(space,id),
  foreign key(space,shipment_id) references parcel_shipment(space,id),
  foreign key(space,tariff_version_id) references tariff_version(space,id),
  -- 跨域原件引用：写入时经 document EvidenceRead 校验存在/租户/摘要，本地保存摘要快照。
  check(source_digest is null or source_digest ~ '^[0-9a-f]{64}$'),
  check(origin='LEGACY' or (source_document_id is not null and length(source_anchor)>0))
);
create index parcel_shipment_input on parcel_shipment_revision(space,input_revision_id,shipment_id);
create index parcel_shipment_contract on parcel_shipment_revision(space,tariff_version_id);
create index parcel_shipment_revision_tracking on parcel_shipment_revision(space,input_revision_id,tracking_normalized);
create index parcel_shipment_page_ids on parcel_shipment_revision(space,input_revision_id,tracking_normalized)
  include(id);

create table carrier_statement(
  id uuid primary key, space varchar(100) not null, carrier varchar(80) not null,
  statement_number varchar(160) not null, period_from date, period_through date,
  unique(space,id), unique(space,carrier,statement_number),
  check(period_from is null or period_through is null or period_through>=period_from)
);

alter table charge_line add column statement_id uuid;
alter table charge_line alter column statement_number type varchar(160);
alter table charge_line alter column external_line_id type varchar(160);
alter table charge_line add constraint charge_line_statement_fk foreign key(space,statement_id) references carrier_statement(space,id);
create unique index charge_business_identity on charge_line(space,statement_id,external_line_id) where external_line_id<>'';

alter table charge_revision add column revision integer not null default 1 check(revision>0);
alter table charge_revision alter column fee_code type varchar(80);
alter table charge_revision add column original_tracking text not null default '';
alter table charge_revision add column currency varchar(3) not null default 'CNY' check(currency in ('CNY','USD'));
alter table charge_revision add column reported_grams numeric check(reported_grams is null or reported_grams>0);
alter table charge_revision add column source_document_id uuid;
alter table charge_revision add column source_anchor text;
alter table charge_revision add column source_digest char(64);
alter table charge_revision add column origin varchar(10) not null default 'LEGACY' check(origin in ('FILE','LEGACY'));
alter table charge_revision add column confirmed boolean not null default false;
alter table charge_revision add column created_at timestamptz not null default now();
alter table charge_revision add constraint charge_revision_revision_uniq unique(space,charge_line_id,revision);
alter table charge_revision add constraint charge_revision_kind_uniq unique(space,id,line_kind);
alter table charge_revision add constraint charge_revision_currency_uniq unique(space,id,currency,shipment_id);
alter table charge_revision add constraint charge_revision_shipment_fk foreign key(space,shipment_id) references parcel_shipment(space,id);
alter table charge_revision add constraint charge_revision_amount_sign check(
  (line_kind='CREDIT' and original_amount<0) or (line_kind='SUPPLEMENT' and original_amount>0)
  or (line_kind='ORIGINAL' and original_amount>=0));
alter table charge_revision add constraint charge_revision_origin_evidence check(
  origin='LEGACY' or (source_document_id is not null and length(source_anchor)>0));
alter table charge_revision add constraint charge_revision_digest_shape check(
  source_digest is null or source_digest ~ '^[0-9a-f]{64}$');

create table input_charge(
  space varchar(100) not null, input_revision_id uuid not null, charge_revision_id uuid not null,
  primary key(space,input_revision_id,charge_revision_id),
  foreign key(space,input_revision_id) references parcel_input_revision(space,id),
  foreign key(space,charge_revision_id) references charge_revision(space,id)
);
create index charge_input on input_charge(space,input_revision_id,charge_revision_id);

alter table charge_adjustment alter column amount drop not null;
alter table charge_adjustment alter column reference_line type varchar(160);
alter table charge_adjustment add column kind varchar(20) check(kind in ('CREDIT','SUPPLEMENT','ORIGINAL'));
alter table charge_adjustment add column target_kind varchar(20) not null default 'ORIGINAL' check(target_kind='ORIGINAL');
alter table charge_adjustment add column shipment_id uuid;
alter table charge_adjustment add column currency varchar(3) check(currency in ('CNY','USD'));
alter table charge_adjustment add column reason text not null default '';
alter table charge_adjustment add column version bigint not null default 0 check(version>=0);
alter table charge_adjustment add column reference_statement varchar(160);
alter table charge_adjustment add column resolved_by varchar(80);
alter table charge_adjustment add column resolved_at timestamptz;

-- 04-B 协议只提交来源修订与金额；补收/冲销类别、币种、交运事实由来源修订推导，避免默认值制造错误关联。
create function audit_fill_adjustment_facts() returns trigger language plpgsql as $$
declare source_kind varchar(20); source_currency varchar(3); source_shipment uuid;
begin
  select c.line_kind,c.currency,c.shipment_id into source_kind,source_currency,source_shipment
    from charge_revision c where c.space=new.space and c.id=new.source_revision_id;
  if not found then return new; end if;
  if new.kind is null then new.kind:=source_kind; end if;
  if new.currency is null then new.currency:=source_currency; end if;
  if new.shipment_id is null then new.shipment_id:=source_shipment; end if;
  return new;
end $$;
create trigger charge_adjustment_facts before insert or update on charge_adjustment
  for each row execute function audit_fill_adjustment_facts();

alter table charge_adjustment add constraint charge_adjustment_kind_complete check(kind is not null and currency is not null);
alter table charge_adjustment add constraint charge_adjustment_source_uniq unique(space,source_revision_id);
alter table charge_adjustment add constraint charge_adjustment_source_kind_fk
  foreign key(space,source_revision_id,kind) references charge_revision(space,id,line_kind);
alter table charge_adjustment add constraint charge_adjustment_target_kind_fk
  foreign key(space,target_revision_id,target_kind) references charge_revision(space,id,line_kind);
alter table charge_adjustment add constraint charge_adjustment_currency_fk
  foreign key(space,source_revision_id,currency,shipment_id) references charge_revision(space,id,currency,shipment_id);
alter table charge_adjustment add constraint charge_adjustment_target_currency_fk
  foreign key(space,target_revision_id,currency,shipment_id) references charge_revision(space,id,currency,shipment_id);
alter table charge_adjustment add constraint charge_adjustment_distinct check(source_revision_id is distinct from target_revision_id);
-- 04-B 协议允许“只登记来源修订与金额”的待处理调整被确认/驳回（目标修订由复核流程补录），
-- 因此宿主原 CHECK(state<>'CONFIRMED' or target/shipment 非空) 改由写入路径校验，不在此库强制。
create index charge_adjustment_pending on charge_adjustment(space,state) where state='PENDING';
create index charge_adjustment_target on charge_adjustment(space,target_revision_id) where state='CONFIRMED';

create table charge_duplicate_review(
  id uuid primary key, space varchar(100) not null,
  charge_line_id uuid not null, canonical_line_id uuid not null,
  state varchar(20) not null check(state in ('CONFIRMED','REJECTED')),
  reason text not null, reviewed_by varchar(80) not null,
  version bigint not null default 0 check(version>=0),
  created_at timestamptz not null default now(),
  unique(space,id), unique(space,charge_line_id),
  foreign key(space,charge_line_id) references charge_line(space,id),
  foreign key(space,canonical_line_id) references charge_line(space,id),
  check(charge_line_id<>canonical_line_id)
);
create index charge_duplicate_review_state on charge_duplicate_review(space,state);

create table expected_charge(
  id uuid primary key, space varchar(100) not null, run_id uuid not null, shipment_revision_id uuid not null,
  tariff_version_id uuid not null, fee_code varchar(10) not null check(fee_code in ('BASE','REMOTE','PEAK')),
  currency varchar(3) not null check(currency='CNY'),
  amount numeric not null check(amount>=0 and scale(amount)<=2 and amount<1000000000000000000),
  formula jsonb not null, unique(space,id), unique(space,run_id,shipment_revision_id,fee_code),
  foreign key(space,run_id) references audit_run(space,id),
  foreign key(space,shipment_revision_id) references parcel_shipment_revision(space,id),
  foreign key(space,tariff_version_id) references tariff_version(space,id)
);
create index expected_charge_run on expected_charge(space,run_id);

alter table charge_assessment alter column difference drop not null;
alter table charge_assessment alter column charge_revision_id drop not null;
alter table charge_assessment add column conclusion varchar(30) not null default 'UNMATCHED'
  check(conclusion in ('MATCHED','UNDERBILLED','OVERBILLED','SUSPECTED_DUPLICATE','UNMATCHED'));
alter table charge_assessment add column net_billed numeric check(scale(net_billed)<=2);
alter table charge_assessment add constraint charge_assessment_expected_fk
  foreign key(space,expected_charge_id) references expected_charge(space,id);
alter table charge_assessment add constraint charge_assessment_unrated check(
  calculation_state='RATED' or (difference is null and conclusion<>'MATCHED' and eligibility<>'ELIGIBLE'));
alter table charge_assessment add constraint charge_assessment_matched check(
  conclusion<>'MATCHED' or (calculation_state='RATED' and quality='VALID' and difference=0 and difference is not null));
alter table charge_assessment add constraint charge_assessment_duplicate check(
  conclusion<>'SUSPECTED_DUPLICATE' or (quality='NEEDS_EVIDENCE' and eligibility<>'ELIGIBLE'));
alter table charge_assessment add constraint charge_assessment_eligible check(
  eligibility<>'ELIGIBLE' or (calculation_state='RATED' and quality='VALID' and difference>0 and difference is not null));
create index assessment_run on charge_assessment(space,run_id,id);

create table charge_finding(
  id uuid primary key, space varchar(100) not null, assessment_id uuid not null,
  code varchar(80) not null, reason text not null,
  evidence_status varchar(20) not null check(evidence_status in ('CONFIRMED','NEEDS_EVIDENCE')),
  unique(space,id), foreign key(space,assessment_id) references charge_assessment(space,id)
);
create index finding_assessment on charge_finding(space,assessment_id,id);

/* ---------- 5. 账单复核（G1：document 存信封/绑定，audit 存复核与确认） ---------- */
create table bill_review(
  space varchar(100) not null, id uuid not null,
  candidate_id uuid, task_id uuid, source_document_id uuid,
  source_kind varchar(10) not null check(source_kind in ('PDF','IMAGE','SHEET')),
  carrier varchar(80) not null, contract_number varchar(80) not null, statement_number varchar(80) not null,
  status varchar(12) not null default 'READY' check(status in ('READY','CONFIRMED')),
  filled_by varchar(80) not null, filled_at timestamptz not null default now(),
  confirmed_by varchar(80), confirmed_at timestamptz, input_revision_id uuid,
  primary key(space,id),
  foreign key(space,input_revision_id) references parcel_input_revision(space,id)
);
create unique index bill_review_candidate on bill_review(space,candidate_id) where candidate_id is not null;
create index bill_review_source on bill_review(space,source_document_id);
create index bill_review_recent on bill_review(space,status,filled_at desc);

create table bill_review_line(
  space varchar(100) not null, bill_id uuid not null,
  line_number int not null check(line_number between 1 and 200),
  external_line_id varchar(160) not null,
  tracking_raw varchar(120) not null, tracking_normalized varchar(80) not null,
  fee_code varchar(80) not null,
  line_kind varchar(12) not null check(line_kind in ('ORIGINAL','SUPPLEMENT','CREDIT')),
  reference_line varchar(160) not null default '',
  billed_grams int not null check(billed_grams>=0),
  amount_cents int not null,
  source_page int check(source_page is null or source_page between 1 and 30),
  anchors jsonb not null default '[]' check(jsonb_typeof(anchors)='array'),
  note varchar(500) not null default '',
  primary key(space,bill_id,line_number),
  foreign key(space,bill_id) references bill_review(space,id),
  check(case line_kind when 'ORIGINAL' then amount_cents>=0 when 'SUPPLEMENT' then amount_cents>0 else amount_cents<0 end)
);

/* ---------- 6. 输入发布指向（V23） ---------- */
alter table parcel_input_revision add column published_run_id uuid;
alter table parcel_input_revision add constraint parcel_input_published_fk
  foreign key(space,published_run_id) references audit_run(space,id);

/* ---------- 7. 告警（G6：补 FORCE RLS） ---------- */
create table audit_alert(
  id uuid primary key default gen_random_uuid(),
  space varchar(64) not null,
  business_type varchar(40) not null, business_id varchar(80) not null, code varchar(80) not null,
  severity varchar(16) not null check(severity in ('INFO','WARNING','CRITICAL')),
  message text not null,
  state varchar(16) not null default 'OPEN' check(state in ('OPEN','ACKNOWLEDGED','RESOLVED')),
  occurrences int not null default 1 check(occurrences>0),
  detail jsonb not null default '{}'::jsonb,
  first_seen_at timestamptz not null default now(), last_seen_at timestamptz not null default now(),
  acknowledged_by varchar(120), acknowledged_at timestamptz,
  resolved_by varchar(120), resolved_at timestamptz
);
create unique index audit_alert_open_once on audit_alert(space,business_type,business_id,code) where state<>'RESOLVED';
create index audit_alert_recent on audit_alert(space,last_seen_at desc);
create index audit_alert_business on audit_alert(space,business_id);
create index audit_event_resource on audit_event(space,resource_id,created_at desc);
alter table audit_event alter column action type varchar(60);
alter table audit_event alter column resource_id type varchar(160);

/* ---------- 8. 不可变与状态守卫（本地快照替代跨库触发器） ---------- */
create function audit_reject_source_mutation() returns trigger language plpgsql as $$
begin
  raise check_violation using message='原始单据不可覆盖或删除，请创建新修订';
end $$;

create function audit_parent_tenant() returns trigger language plpgsql as $$
declare parent_space varchar(100);
begin
  if tg_table_name='audit_run' then
    if new.dataset_id is null then return new; end if;
    select space into parent_space from dataset where id=new.dataset_id;
  else
    select space into parent_space from audit_run where id=new.run_id;
  end if;
  if parent_space is null and (tg_table_name='audit_run' or new.space is null) then
    raise foreign_key_violation using message='父记录不可访问或不存在';
  end if;
  if new.space is null then new.space=parent_space;
  elsif parent_space is not null and new.space<>parent_space then
    raise foreign_key_violation using message='禁止跨租户关联';
  end if;
  return new;
end $$;
create trigger audit_run_tenant before insert or update on audit_run for each row execute function audit_parent_tenant();
create trigger shipment_result_tenant before insert or update on shipment_result for each row execute function audit_parent_tenant();

create function audit_sync_directory() returns trigger language plpgsql security definer set search_path=public,pg_temp as $$
begin
  if tg_table_name='dataset' then
    insert into audit_schedule_directory values(new.id,new.space,new.scheduled)
      on conflict(id) do update set space=excluded.space,scheduled=excluded.scheduled;
  else
    insert into audit_run_directory values(new.id,new.space,new.status,new.job_execution_id)
      on conflict(id) do update set space=excluded.space,status=excluded.status,job_execution_id=excluded.job_execution_id;
  end if;
  return new;
end $$;
create trigger dataset_directory after insert or update on dataset for each row execute function audit_sync_directory();
create trigger run_directory after insert or update on audit_run for each row execute function audit_sync_directory();

create function audit_due_datasets() returns table(id uuid,space varchar) language sql security definer
set search_path=public,pg_temp as $$
  select id,space from audit_schedule_directory where scheduled
$$;
create function audit_open_runs() returns table(id uuid,space varchar,job_execution_id bigint) language sql security definer
set search_path=public,pg_temp as $$
  select id,space,job_execution_id from audit_run_directory where status in ('STARTING','RUNNING','FAILED')
$$;
revoke all on function audit_due_datasets(),audit_open_runs() from public;

create function audit_charge_facts_immutable() returns trigger language plpgsql as $$
begin
  if (to_jsonb(old)-'confirmed') is distinct from (to_jsonb(new)-'confirmed') then
    raise check_violation using message='收费原始值不可覆盖，请创建更正修订';
  end if;
  return new;
end $$;
create trigger charge_facts_immutable before update on charge_revision
  for each row execute function audit_charge_facts_immutable();
create trigger charge_revision_delete before delete on charge_revision
  for each row execute function audit_reject_source_mutation();
create trigger shipment_revision_immutable before update or delete on parcel_shipment_revision
  for each row execute function audit_reject_source_mutation();
create trigger expected_charge_immutable before update or delete on expected_charge
  for each row execute function audit_reject_source_mutation();
create trigger charge_assessment_immutable before update or delete on charge_assessment
  for each row execute function audit_reject_source_mutation();
create trigger charge_finding_immutable before update or delete on charge_finding
  for each row execute function audit_reject_source_mutation();
create trigger charge_duplicate_review_immutable before update or delete on charge_duplicate_review
  for each row execute function audit_reject_source_mutation();
create trigger tariff_review_immutable before update or delete on tariff_field_review
  for each row execute function audit_reject_source_mutation();

-- G5：只读本库候选快照，不再跨库读 document 的 tariff_candidate。
create function audit_candidate_usable() returns trigger language plpgsql as $$
begin
  if new.candidate_id is not null and exists(
    select 1 from tariff_candidate_ref c where c.space=new.space and c.id=new.candidate_id and c.parse_status='FAILED') then
    raise check_violation using message='解析失败的原件不能生成有效费率草稿';
  end if;
  return new;
end $$;
create trigger candidate_usable before insert or update of candidate_id on tariff_version
  for each row execute function audit_candidate_usable();

create function audit_tariff_review_guard() returns trigger language plpgsql as $$
declare lifecycle text[]:=array['status','revision_no','supersedes_id','submitted_by','submitted_at',
 'reviewed_by','reviewed_at','returned_by','returned_at','return_reason','withdrawn_by','withdrawn_at',
 'published_at','published_by'];
begin
 if tg_op='INSERT' then
  new.evidence_required := exists(select 1 from tariff_candidate_ref c
    where c.space=new.space and c.id=new.candidate_id and c.parse_status='READY');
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
   select 1 from tariff_field_review r join tariff_candidate_ref c on c.space=r.space and c.id=r.candidate_id
   where r.space=new.space and r.version_id=new.id and r.candidate_id=new.candidate_id
    and r.terms_snapshot=new.terms and r.source_hash=c.source_hash) then
   raise check_violation using message='请先完成当前合同全部字段的证据复核';
  end if;
 end if;
 return new;
end $$;
create trigger tariff_review_guard before insert or update on tariff_version
  for each row execute function audit_tariff_review_guard();

create function audit_rate_mapping_guard() returns trigger language plpgsql as $$
declare editable boolean;
begin
 select v.status in ('DRAFT','RETURNED','IN_REVIEW') into editable
  from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id
  where l.space=case when tg_op='DELETE' then old.space else new.space end
    and l.attachment_id=case when tg_op='DELETE' then old.attachment_id else new.attachment_id end;
 if editable is not true then raise check_violation using message='合同已发布或撤回，费率映射不可改写'; end if;
 return case when tg_op='DELETE' then old else new end;
end $$;
create trigger tariff_rate_mapping_guard before insert or update or delete on tariff_rate_mapping
  for each row execute function audit_rate_mapping_guard();

-- G5：账单复核行只读本地复核信封状态。
create function audit_bill_candidate_guard() returns trigger language plpgsql as $$
begin
 if tg_op='INSERT' then return new; end if;
 if old.status='CONFIRMED' then raise check_violation using message='已确认的账单候选不可改写';
 end if;
 return new;
end $$;
create trigger bill_candidate_guard before update or delete on bill_review
  for each row execute function audit_bill_candidate_guard();
create function audit_bill_line_guard() returns trigger language plpgsql as $$
declare state varchar(12);
begin
 select status into state from bill_review
  where space=case when tg_op='DELETE' then old.space else new.space end
    and id=case when tg_op='DELETE' then old.bill_id else new.bill_id end;
 if state is distinct from 'READY' then raise check_violation using message='账单候选确认后明细不可改写';
 end if;
 return case when tg_op='DELETE' then old else new end;
end $$;
create trigger bill_line_guard before insert or update or delete on bill_review_line
  for each row execute function audit_bill_line_guard();

create function audit_run_terminal_guard() returns trigger language plpgsql as $$
begin
 if old.input_revision_id is null then return new; end if;
 if old.status in ('COMPLETED','CANCELLED') and new.status is distinct from old.status then
  raise check_violation using message='已结束的复算批次不可重新执行';
 end if;
 if old.status='COMPLETED' and (new.chunk_offset is distinct from old.chunk_offset
  or new.fencing_token is distinct from old.fencing_token) then
  raise check_violation using message='已完成的复算批次检查点不可改写';
 end if;
 return new;
end $$;
create trigger audit_run_terminal_guard before update on audit_run
  for each row execute function audit_run_terminal_guard();

/* ---------- 9. V35 源事实互斥（整组随 audit，语义与宿主一致） ---------- */
create table reconciliation_resource_lock(
  space varchar(100) not null,resource_key varchar(1024) not null,
  primary key(space,resource_key)
);

create function audit_reconciliation_manifest(tenant text,input_id uuid) returns jsonb
language sql stable set search_path=public,pg_temp as $$
 with v as materialized (
  select * from parcel_shipment_revision where space=tenant and input_revision_id=input_id
 ), charges as materialized (
  select c.* from charge_revision c where c.space=tenant and
   (c.shipment_id in (select shipment_id from v) or exists(select 1 from input_charge i
    where i.space=c.space and i.input_revision_id=input_id and i.charge_revision_id=c.id))
 ), adjustments as materialized (
  select a.* from charge_adjustment a
  join charge_revision s on s.space=a.space and s.id=a.source_revision_id
  join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
  join carrier_statement st on st.space=sl.space and st.id=sl.statement_id
  where a.space=tenant and (a.shipment_id in(select shipment_id from v)
   or s.shipment_id in(select shipment_id from v)
   or exists(select 1 from carrier_statement rst
    join charge_line rl on rl.space=rst.space and rl.statement_id=rst.id
    join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id
    where rst.space=a.space and rst.carrier=st.carrier
     and rst.statement_number=coalesce(a.reference_statement,st.statement_number)
     and rl.external_line_id=a.reference_line and rc.line_kind='ORIGINAL'
     and rc.shipment_id in(select shipment_id from v)))
 ), relevant as materialized (
  select * from charges union
  select c.* from charge_revision c where c.space=tenant and c.id in
   (select source_revision_id from adjustments union select target_revision_id from adjustments)
 ), lines as materialized (
  select l.*,st.carrier,st.statement_number as statement_no from charge_line l
  join carrier_statement st on st.space=l.space and st.id=l.statement_id
  where l.space=tenant and l.id in(select charge_line_id from relevant)
 ), reviews as materialized (
  select d.* from charge_duplicate_review d where d.space=tenant
   and d.charge_line_id in(select charge_line_id from relevant)
 ), tariffs as materialized (
  select t.* from tariff_version t where t.space=tenant and (t.id in(select tariff_version_id from v)
   or (t.status='PUBLISHED' and exists(select 1 from parcel_input_revision i
    where i.space=t.space and i.id=input_id and i.carrier=t.carrier and i.contract_number=t.contract)))
 ), facts as (
  select jsonb_build_object(
   'input',(select jsonb_build_array(i.id,i.dataset_id,i.carrier,i.contract_number,d.sha256)
    from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id
    where i.space=tenant and i.id=input_id),
   'shipments',(select coalesce(jsonb_agg(to_jsonb(v) order by id),'[]') from v),
   'charges',(select coalesce(jsonb_agg(to_jsonb(c) order by id),'[]') from relevant c),
   'lines',(select coalesce(jsonb_agg(to_jsonb(l) order by id),'[]') from lines l),
   'adjustments',(select coalesce(jsonb_agg(to_jsonb(a) order by id),'[]') from adjustments a),
   'reviews',(select coalesce(jsonb_agg(to_jsonb(d) order by id),'[]') from reviews d),
   'tariffs',(select coalesce(jsonb_agg(jsonb_build_array(id,status,start_date,end_date,terms) order by id),'[]') from tariffs)
  ) as value
 ), resource_keys as (
  select 'I:'||input_id as key
  union select 'S:'||shipment_id from v
  union select 'B:'||jsonb_build_array(carrier,statement_no,external_line_id)::text from lines
  union select 'C:'||jsonb_build_array(i.carrier,i.contract_number)::text from parcel_input_revision i
   where i.space=tenant and i.id=input_id
  union select 'C:'||jsonb_build_array(carrier,contract)::text from tariffs
  union select 'B:'||jsonb_build_array(st.carrier,coalesce(a.reference_statement,st.statement_number),a.reference_line)::text
   from adjustments a join charge_revision s on s.space=a.space and s.id=a.source_revision_id
   join charge_line l on l.space=s.space and l.id=s.charge_line_id
   join carrier_statement st on st.space=l.space and st.id=l.statement_id
 ), identities as (
  select jsonb_build_object(
   'shipments',(select coalesce(jsonb_agg(id order by id),'[]') from v),
   'charges',(select coalesce(jsonb_agg(jsonb_build_array(id,revision) order by id),'[]') from relevant),
   'adjustments',(select coalesce(jsonb_agg(jsonb_build_array(id,version,source_revision_id,target_revision_id) order by id),'[]') from adjustments),
   'reviews',(select coalesce(jsonb_agg(jsonb_build_array(id,version) order by id),'[]') from reviews),
   'tariffs',(select coalesce(jsonb_agg(id order by id),'[]') from tariffs)) as value
 )
 select jsonb_build_object('version',1,'digest',encode(sha256(convert_to(f.value::text,'UTF8')),'hex'),
  'identities',i.value,'resources',(select jsonb_agg(key order by key) from resource_keys))
 from facts f cross join identities i
$$;
alter function audit_reconciliation_manifest(text,uuid) set jit=off;
alter function audit_reconciliation_manifest(text,uuid) set timezone='UTC';

create function audit_lock_reconciliation_resources(tenant text,resources jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
declare previous_timeout text:=current_setting('lock_timeout');
begin
 if current_setting('audit.tenant',true) is distinct from tenant and not exists(
  select 1 from pg_class c join pg_roles r on r.oid=c.relowner
  where c.oid='public.reconciliation_resource_lock'::regclass and r.rolname=session_user) then
  raise insufficient_privilege using message='资源锁缺少已验证租户上下文';
 end if;
 perform set_config('lock_timeout','500ms',true);
 begin
  insert into reconciliation_resource_lock(space,resource_key)
   select tenant,value from jsonb_array_elements_text(resources)
   group by value order by value on conflict do nothing;
  perform l.resource_key from reconciliation_resource_lock l
   where l.space=tenant and l.resource_key in(select jsonb_array_elements_text(resources))
   order by l.resource_key for update nowait;
 exception when lock_not_available then
  perform set_config('lock_timeout',previous_timeout,true);
  raise exception using errcode='P0206',message='相关源事实正在更新或复算，请稍后重试';
 end;
 perform set_config('lock_timeout',previous_timeout,true);
end $$;
revoke all on function audit_lock_reconciliation_resources(text,jsonb) from public;

create function audit_assert_reconciliation_writable(tenant text,resources jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
begin
 if jsonb_array_length(resources)=0 then return; end if;
 perform audit_lock_reconciliation_resources(tenant,resources);
 if exists(select 1 from audit_run r where r.space=tenant and r.input_revision_id is not null
  and r.status in ('QUEUED','RUNNING') and (r.input_manifest->'resources') ?|
   array(select jsonb_array_elements_text(resources))) then
  raise exception using errcode='P0206',message='相关输入正在复算，请待完成或取消后重试';
 end if;
end $$;
revoke all on function audit_assert_reconciliation_writable(text,jsonb) from public;

create function audit_reconciliation_source_resources(kind text,row_data jsonb) returns jsonb
language plpgsql stable set search_path=public,pg_temp as $$
declare tenant text:=row_data->>'space'; keys jsonb:='[]'; ids uuid[]; extra jsonb;
begin
 if kind in ('parcel_shipment_revision','input_charge') then
  return jsonb_build_array('I:'||(row_data->>'input_revision_id'));
 elsif kind='parcel_input_revision' then
  return jsonb_build_array('I:'||(row_data->>'id'));
 elsif kind='dataset' then
  select coalesce(jsonb_agg('I:'||i.id),'[]') into extra from parcel_input_revision i
   where i.space=tenant and i.dataset_id=(row_data->>'id')::uuid;
  return extra;
 elsif kind='parcel_shipment' then
  return jsonb_build_array('S:'||(row_data->>'id'));
 elsif kind='tariff_version' then
  if row_data->>'status' in ('PUBLISHED','WITHDRAWN') then
   return jsonb_build_array('C:'||jsonb_build_array(row_data->>'carrier',row_data->>'contract')::text);
  end if;
  return keys;
 elsif kind='charge_revision' then
  ids:=array[(row_data->>'charge_line_id')::uuid];
  if row_data->>'shipment_id' is not null then
   keys:=jsonb_build_array('S:'||(row_data->>'shipment_id'));
  end if;
 elsif kind='charge_duplicate_review' then
  ids:=array[(row_data->>'charge_line_id')::uuid,(row_data->>'canonical_line_id')::uuid];
 elsif kind='charge_line' then
  select jsonb_build_array('B:'||jsonb_build_array(st.carrier,st.statement_number,row_data->>'external_line_id')::text)
   into extra from carrier_statement st where st.space=tenant and st.id=(row_data->>'statement_id')::uuid;
  return coalesce(extra,keys);
 elsif kind='carrier_statement' then
  select coalesce(jsonb_agg('B:'||jsonb_build_array(row_data->>'carrier',row_data->>'statement_number',l.external_line_id)::text),'[]')
   into extra from charge_line l where l.space=tenant and l.statement_id=(row_data->>'id')::uuid;
  return extra;
 elsif kind='charge_adjustment' then
  select array_agg(c.charge_line_id) into ids from charge_revision c where c.space=tenant
   and c.id in ((row_data->>'source_revision_id')::uuid,(row_data->>'target_revision_id')::uuid);
  if row_data->>'shipment_id' is not null then
   keys:=jsonb_build_array('S:'||(row_data->>'shipment_id'));
  end if;
  select jsonb_build_array('B:'||jsonb_build_array(st.carrier,coalesce(row_data->>'reference_statement',st.statement_number),row_data->>'reference_line')::text)
   into extra from charge_revision c join charge_line l on l.space=c.space and l.id=c.charge_line_id
   join carrier_statement st on st.space=l.space and st.id=l.statement_id
   where c.space=tenant and c.id=(row_data->>'source_revision_id')::uuid;
  keys:=keys||coalesce(extra,'[]');
 end if;
 select coalesce(jsonb_agg('B:'||jsonb_build_array(st.carrier,st.statement_number,l.external_line_id)::text),'[]')
  into extra from charge_line l join carrier_statement st on st.space=l.space and st.id=l.statement_id
  where l.space=tenant and l.id=any(ids);
 return keys||extra;
end
$$;

create function audit_reconciliation_source_guard() returns trigger language plpgsql
set search_path=public,pg_temp as $$
declare changed jsonb; tenant text; resources jsonb;
begin
 if tg_op='UPDATE' and tg_table_name='parcel_input_revision' then
  select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n join old_rows o using(space,id)
   where (to_jsonb(n)-array['status','published_at','published_run_id','version'])
    is distinct from (to_jsonb(o)-array['status','published_at','published_run_id','version']);
 elsif tg_op='UPDATE' and tg_table_name='dataset' then
  select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n join old_rows o using(space,id)
   where (n.sha256,n.kind,n.body) is distinct from (o.sha256,o.kind,o.body);
 else
 if tg_op='INSERT' then select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n;
 elsif tg_op='DELETE' then select coalesce(jsonb_agg(to_jsonb(o)),'[]') into changed from old_rows o;
 else select coalesce(jsonb_agg(j),'[]') into changed from (
  select to_jsonb(n) j from new_rows n union all select to_jsonb(o) from old_rows o) both_versions;
 end if;
 end if;
 for tenant in select distinct j->>'space' from jsonb_array_elements(changed) j order by 1 loop
  select coalesce(jsonb_agg(distinct key order by key),'[]') into resources
   from jsonb_array_elements(changed) j
   cross join lateral jsonb_array_elements_text(audit_reconciliation_source_resources(tg_table_name,j)) key
   where j->>'space'=tenant;
  perform audit_assert_reconciliation_writable(tenant,resources);
 end loop;
 return null;
end $$;

do $$
declare relation text;
begin
 foreach relation in array array['charge_revision','charge_adjustment','charge_duplicate_review',
  'input_charge','parcel_shipment_revision','parcel_shipment','charge_line','carrier_statement','tariff_version',
  'parcel_input_revision','dataset'] loop
  execute format('create trigger reconciliation_source_insert after insert on %I referencing new table as new_rows for each statement execute function audit_reconciliation_source_guard()',relation);
  execute format('create trigger reconciliation_source_update after update on %I referencing old table as old_rows new table as new_rows for each statement execute function audit_reconciliation_source_guard()',relation);
  execute format('create trigger reconciliation_source_delete after delete on %I referencing old table as old_rows for each statement execute function audit_reconciliation_source_guard()',relation);
 end loop;
end $$;

create function audit_reconciliation_manifest_guard() returns trigger language plpgsql as $$
begin
 if old.input_manifest is not null and new.input_manifest is distinct from old.input_manifest then
  raise check_violation using message='复算输入清单已固定，请创建新复算任务';
 end if;
 return new;
end $$;
create trigger reconciliation_manifest_immutable before update on audit_run
  for each row execute function audit_reconciliation_manifest_guard();

/* ---------- 10. 租户边界（FORCE RLS，不查询身份表） ---------- */
do $$
declare relation text;
begin
 foreach relation in array array['dataset','carrier','tariff_version','tariff_candidate_ref','tariff_field_review',
  'tariff_version_attachment','tariff_rate_mapping','parcel_input_revision','audit_run_directory',
  'audit_schedule_directory','shipment_result','parcel_shipment','parcel_shipment_revision','carrier_statement',
  'input_charge','charge_duplicate_review','expected_charge',
  'charge_finding','bill_review','bill_review_line','audit_alert',
  'reconciliation_resource_lock'] loop
  execute format('alter table %I enable row level security',relation);
  execute format('alter table %I force row level security',relation);
  execute format('create policy tenant_boundary on %I using (space=nullif(current_setting(''audit.tenant'',true),'''')) with check (space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
 end loop;
end $$;
