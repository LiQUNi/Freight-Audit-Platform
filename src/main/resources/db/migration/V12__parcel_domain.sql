create table parcel_input_revision(
 id uuid primary key,space varchar(100) not null,dataset_id uuid not null,
 carrier varchar(80) not null,contract_number varchar(80) not null,
 route varchar(10) not null check(route='CN-US'),service varchar(30) not null check(service='STANDARD_PARCEL'),
 currency varchar(3) not null check(currency='CNY'),origin varchar(10) not null check(origin in ('FILE','LEGACY')),
 status varchar(20) not null default 'DRAFT' check(status in ('DRAFT','PUBLISHED','FAILED')),
 version bigint not null default 0 check(version>=0),created_by varchar(80) not null,
 created_at timestamptz not null default now(),published_at timestamptz,
 unique(space,id),unique(space,dataset_id),foreign key(space,dataset_id) references dataset(space,id),
 check((status='PUBLISHED')=(published_at is not null))
);
create table parcel_shipment(
 id uuid primary key,space varchar(100) not null,carrier varchar(80) not null,
 tracking_normalized varchar(120) not null check(tracking_normalized ~ '^[A-Z0-9_-]{1,120}$'),
 unique(space,id),unique(space,carrier,tracking_normalized)
);
create table parcel_shipment_revision(
 id uuid primary key,space varchar(100) not null,input_revision_id uuid not null,shipment_id uuid not null,
 original_tracking text not null,ship_date date not null,
 scale_grams numeric not null check(scale_grams>0 and scale(scale_grams)<=6),
 length_cm numeric not null check(length_cm>0 and scale(length_cm)<=6),
 width_cm numeric not null check(width_cm>0 and scale(width_cm)<=6),
 height_cm numeric not null check(height_cm>0 and scale(height_cm)<=6),
 mass_unit varchar(4) not null default 'g' check(mass_unit='g'),
 dimension_unit varchar(4) not null default 'cm' check(dimension_unit='cm'),
 remote_authorized boolean not null,status varchar(40) not null check(status in ('HANDED_OVER','LABEL_CANCELLED_BEFORE_HANDOVER')),
 source_document_id uuid,source_anchor text,origin varchar(10) not null check(origin in ('FILE','LEGACY')),
 unique(space,id),unique(space,input_revision_id,shipment_id),
 foreign key(space,input_revision_id) references parcel_input_revision(space,id),
 foreign key(space,shipment_id) references parcel_shipment(space,id),
 foreign key(space,source_document_id) references source_document(space,id),
 check(origin='LEGACY' or (source_document_id is not null and length(source_anchor)>0))
);
create table carrier_statement(
 id uuid primary key,space varchar(100) not null,carrier varchar(80) not null,
 statement_number varchar(160) not null,period_from date,period_through date,
 unique(space,id),unique(space,carrier,statement_number),
 check(period_from is null or period_through is null or period_through>=period_from)
);
create table charge_line(
 id uuid primary key,space varchar(100) not null,statement_id uuid not null,
 external_line_id varchar(160),identity_status varchar(20) not null default 'UNCONFIRMED' check(identity_status in ('UNCONFIRMED','CONFIRMED')),
 unique(space,id),foreign key(space,statement_id) references carrier_statement(space,id)
);
create unique index charge_business_identity on charge_line(space,statement_id,external_line_id) where external_line_id is not null;
create table charge_revision(
 id uuid primary key,space varchar(100) not null,charge_line_id uuid not null,revision integer not null check(revision>0),
 shipment_id uuid,original_tracking text not null,fee_code varchar(80) not null,
 line_kind varchar(20) not null check(line_kind in ('ORIGINAL','SUPPLEMENT','CREDIT')),
 currency varchar(3) not null check(currency in ('CNY','USD')),
 original_amount numeric not null check(scale(original_amount)<=2 and abs(original_amount)<1000000000000000000),
 reported_grams numeric check(reported_grams is null or reported_grams>0),
 source_document_id uuid,source_anchor text,origin varchar(10) not null check(origin in ('FILE','LEGACY')),
 confirmed boolean not null default false,created_at timestamptz not null default now(),
 unique(space,id),unique(space,charge_line_id,revision),unique(space,id,line_kind),unique(space,id,currency,shipment_id),
 foreign key(space,charge_line_id) references charge_line(space,id),
 foreign key(space,shipment_id) references parcel_shipment(space,id),
 foreign key(space,source_document_id) references source_document(space,id),
 check((line_kind='CREDIT' and original_amount<0) or (line_kind='SUPPLEMENT' and original_amount>0) or (line_kind='ORIGINAL' and original_amount>=0)),
 check(origin='LEGACY' or (source_document_id is not null and length(source_anchor)>0))
);
create table input_charge(
 space varchar(100) not null,input_revision_id uuid not null,charge_revision_id uuid not null,
 primary key(space,input_revision_id,charge_revision_id),
 foreign key(space,input_revision_id) references parcel_input_revision(space,id),
 foreign key(space,charge_revision_id) references charge_revision(space,id)
);
create table charge_adjustment(
 id uuid primary key,space varchar(100) not null,source_revision_id uuid not null,target_revision_id uuid,
 kind varchar(20) not null check(kind in ('CREDIT','SUPPLEMENT')),
 target_kind varchar(20) not null default 'ORIGINAL' check(target_kind='ORIGINAL'),
 shipment_id uuid,currency varchar(3) not null check(currency in ('CNY','USD')),
 state varchar(20) not null check(state in ('PENDING','CONFIRMED','REJECTED')),
 reason text not null,version bigint not null default 0 check(version>=0),
 unique(space,id),unique(space,source_revision_id),
 foreign key(space,source_revision_id,kind) references charge_revision(space,id,line_kind),
 foreign key(space,target_revision_id,target_kind) references charge_revision(space,id,line_kind),
 foreign key(space,source_revision_id,currency,shipment_id) references charge_revision(space,id,currency,shipment_id),
 foreign key(space,target_revision_id,currency,shipment_id) references charge_revision(space,id,currency,shipment_id),
 check(source_revision_id is distinct from target_revision_id),
 check(state<>'CONFIRMED' or (target_revision_id is not null and shipment_id is not null))
);
alter table tariff_version add unique(space,id);
create table expected_charge(
 id uuid primary key,space varchar(100) not null,run_id uuid not null,shipment_revision_id uuid not null,
 tariff_version_id uuid not null,fee_code varchar(10) not null check(fee_code in ('BASE','REMOTE','PEAK')),
 currency varchar(3) not null check(currency='CNY'),amount numeric not null check(amount>=0 and scale(amount)<=2 and amount<1000000000000000000),
 formula jsonb not null,unique(space,id),unique(space,run_id,shipment_revision_id,fee_code),
 foreign key(space,run_id) references audit_run(space,id),
 foreign key(space,shipment_revision_id) references parcel_shipment_revision(space,id),
 foreign key(space,tariff_version_id) references tariff_version(space,id)
);
create table charge_assessment(
 id uuid primary key,space varchar(100) not null,run_id uuid not null,
 expected_charge_id uuid,charge_revision_id uuid,
 calculation_state varchar(20) not null check(calculation_state in ('NOT_RUN','RATED','UNRATEABLE')),
 quality varchar(20) not null check(quality in ('VALID','NEEDS_EVIDENCE','INVALID')),
 conclusion varchar(30) not null check(conclusion in ('MATCHED','UNDERBILLED','OVERBILLED','SUSPECTED_DUPLICATE','UNMATCHED')),
 eligibility varchar(30) not null check(eligibility in ('INELIGIBLE','NEEDS_REVIEW','ELIGIBLE','ALREADY_REGISTERED')),
 currency varchar(3) not null check(currency in ('CNY','USD')),
 net_billed numeric check(scale(net_billed)<=2),difference numeric check(scale(difference)<=2),
 unique(space,id),foreign key(space,run_id) references audit_run(space,id),
 foreign key(space,expected_charge_id) references expected_charge(space,id),
 foreign key(space,charge_revision_id) references charge_revision(space,id),
 check(calculation_state='RATED' or (difference is null and conclusion<>'MATCHED' and eligibility<>'ELIGIBLE')),
 check(conclusion<>'MATCHED' or (calculation_state='RATED' and quality='VALID' and difference=0 and difference is not null)),
 check(conclusion<>'SUSPECTED_DUPLICATE' or (quality='NEEDS_EVIDENCE' and eligibility<>'ELIGIBLE')),
 check(eligibility<>'ELIGIBLE' or (calculation_state='RATED' and quality='VALID' and difference>0 and difference is not null))
);
create table charge_finding(
 id uuid primary key,space varchar(100) not null,assessment_id uuid not null,
 code varchar(80) not null,reason text not null,evidence_status varchar(20) not null check(evidence_status in ('CONFIRMED','NEEDS_EVIDENCE')),
 unique(space,id),foreign key(space,assessment_id) references charge_assessment(space,id)
);
create table confirmed_difference(
 id uuid primary key,space varchar(100) not null,charge_line_id uuid not null,obligation_key varchar(300) not null,
 currency varchar(3) not null check(currency in ('CNY','USD')),
 confirmed_amount numeric not null check(confirmed_amount>=0 and scale(confirmed_amount)<=2),
 version bigint not null default 0 check(version>=0),reason text not null,
 unique(space,id),unique(space,charge_line_id,obligation_key),
 foreign key(space,charge_line_id) references charge_line(space,id)
);
create table case_allocation(
 id uuid primary key,space varchar(100) not null,case_id uuid not null,difference_id uuid not null,
 amount numeric not null check(amount>0 and scale(amount)<=2),
 state varchar(20) not null check(state in ('RESERVED','REGISTERED','RELEASED')),
 created_at timestamptz not null default now(),unique(space,id),
 foreign key(space,case_id) references dispute_case(space,id),
 foreign key(space,difference_id) references confirmed_difference(space,id)
);
create index allocation_difference on case_allocation(space,difference_id,state);
create index parcel_shipment_input on parcel_shipment_revision(space,input_revision_id,shipment_id);
create index charge_input on input_charge(space,input_revision_id,charge_revision_id);
create index assessment_run on charge_assessment(space,run_id,id);

do $$
declare relation text;
begin
 foreach relation in array array['parcel_input_revision','parcel_shipment','parcel_shipment_revision','carrier_statement','charge_line',
  'charge_revision','input_charge','charge_adjustment','expected_charge','charge_assessment','charge_finding','confirmed_difference','case_allocation'] loop
  execute format('alter table %I enable row level security',relation);
  execute format('alter table %I force row level security',relation);
  execute format('create policy tenant_boundary on %I using(space=nullif(current_setting(''audit.tenant'',true),'''')) with check(space=nullif(current_setting(''audit.tenant'',true),''''))',relation);
 end loop;
end $$;
