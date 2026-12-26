-- D07: ordered image receipts (contract or bill) and bill candidates awaiting
-- human confirmation. Every image part keeps its own immutable original row.
alter table document_task drop constraint document_task_kind_check;
alter table document_task add constraint document_task_kind_check
 check(kind in ('CONTRACT_PDF','CONTRACT_DOCX','CONTRACT_IMAGE','BILL_PDF','BILL_IMAGE'));
-- A group of at most ten images is received as one task; each part is limited
-- to 10 MiB by the receiver, the group to 50 MiB.
alter table document_task drop constraint document_task_byte_size_check;
alter table document_task add constraint document_task_byte_size_check check(byte_size between 1 and 52428800);
alter table document_task add column context jsonb not null default '{}'
 check(jsonb_typeof(context)='object');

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
 for each row execute function audit_reject_source_mutation();

alter table tariff_candidate add column purpose varchar(10) not null default 'CONTRACT'
 check(purpose in ('CONTRACT','BILL'));
alter table tariff_candidate drop constraint tariff_candidate_source_kind_check;
alter table tariff_candidate add constraint tariff_candidate_source_kind_check
 check(source_kind in ('PDF','DOCX','IMAGE'));
alter table tariff_field_review drop constraint tariff_field_review_source_kind_check;
alter table tariff_field_review add constraint tariff_field_review_source_kind_check
 check(source_kind in ('PDF','DOCX','IMAGE'));

-- A bill candidate is the receipt-side counterpart of a contract candidate: the
-- OCR pages are evidence, the typed lines are what the reviewer confirms.
create table bill_candidate(
 space varchar(100) not null,id uuid not null,
 task_id uuid not null,candidate_id uuid not null,source_document_id uuid not null,
 carrier varchar(80) not null,contract_number varchar(80) not null,statement_number varchar(80) not null,
 source_kind varchar(10) not null check(source_kind in ('PDF','IMAGE')),
 status varchar(12) not null default 'READY' check(status in ('READY','CONFIRMED')),
 filled_by varchar(80) not null,filled_at timestamptz not null default now(),
 confirmed_by varchar(80),confirmed_at timestamptz,input_revision_id uuid,
 primary key(space,id),unique(space,task_id),unique(space,candidate_id),
 foreign key(space,task_id) references document_task(space,id),
 foreign key(space,candidate_id) references tariff_candidate(space,id),
 foreign key(space,source_document_id) references source_document(space,id),
 foreign key(space,input_revision_id) references parcel_input_revision(space,id)
);
alter table bill_candidate enable row level security;
alter table bill_candidate force row level security;
create policy tenant_boundary on bill_candidate using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

create table bill_candidate_line(
 space varchar(100) not null,bill_id uuid not null,
 line_number int not null check(line_number between 1 and 200),
 external_line_id varchar(160) not null,
 tracking_raw varchar(120) not null,tracking_normalized varchar(80) not null,
 fee_code varchar(80) not null,
 line_kind varchar(12) not null check(line_kind in ('ORIGINAL','SUPPLEMENT','CREDIT')),
 reference_line varchar(160) not null default '',
 billed_grams int not null check(billed_grams>=0),
 amount_cents int not null,
 source_page int check(source_page is null or source_page between 1 and 30),
 anchors jsonb not null default '[]' check(jsonb_typeof(anchors)='array'),
 note varchar(500) not null default '',
 primary key(space,bill_id,line_number),
 foreign key(space,bill_id) references bill_candidate(space,id),
 check(case line_kind when 'ORIGINAL' then amount_cents>=0 when 'SUPPLEMENT' then amount_cents>0 else amount_cents<0 end)
);
alter table bill_candidate_line enable row level security;
alter table bill_candidate_line force row level security;
create policy tenant_boundary on bill_candidate_line using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- A confirmed candidate is a business fact: neither its header nor its lines can
-- be rewritten afterwards.
create function audit_bill_candidate_guard() returns trigger language plpgsql as $$
begin
 if tg_op='INSERT' then return new; end if;
 if old.status='CONFIRMED' then raise check_violation using message='已确认的账单候选不可改写';
 end if;
 return new;
end $$;
create trigger bill_candidate_guard before update or delete on bill_candidate
 for each row execute function audit_bill_candidate_guard();

create function audit_bill_line_guard() returns trigger language plpgsql as $$
declare state varchar(12);
begin
 select status into state from bill_candidate
  where space=case when tg_op='DELETE' then old.space else new.space end
    and id=case when tg_op='DELETE' then old.bill_id else new.bill_id end;
 if state is distinct from 'READY' then raise check_violation using message='账单候选确认后明细不可改写';
 end if;
 return case when tg_op='DELETE' then old else new end;
end $$;
create trigger bill_line_guard before insert or update or delete on bill_candidate_line
 for each row execute function audit_bill_line_guard();
