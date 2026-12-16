-- D12: a provider statement received as CSV/XLSX is reviewed and confirmed by the
-- same bill candidate flow, but it has no OCR task or page set. The original file
-- is still stored as an immutable source document, so only the task/page binding is
-- optional while the evidence link stays mandatory.
alter table bill_candidate alter column task_id drop not null;
alter table bill_candidate alter column candidate_id drop not null;
alter table bill_candidate drop constraint bill_candidate_source_kind_check;
alter table bill_candidate add constraint bill_candidate_source_kind_check
 check(source_kind in ('PDF','IMAGE','SHEET'));
create index bill_candidate_source on bill_candidate(space,source_document_id);
