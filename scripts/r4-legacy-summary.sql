-- Aggregate digests only: no document text, credentials or personal data in output.
with snapshots as (
 select 'app_user' as relation,username::text as identity,to_jsonb(t) as payload from app_user t
 union all select 'dataset',id::text,to_jsonb(t) from dataset t
 union all select 'audit_run',id::text,to_jsonb(t)-array['space','input_revision_id','input_digest','implementation_id','chunk_offset','total_units','fencing_token','lease_owner','lease_expires_at','cancel_requested','cancelled_at','started_at'] from audit_run t
 union all select 'shipment_result',run_id::text||':'||tracking_id,
   to_jsonb(t)-array['space','queue_body','claim_fingerprint','queue_invoice','queue_carrier','queue_channel','queue_date','queue_quality_ok'] from shipment_result t
 union all select 'dispute_case',id::text,to_jsonb(t)-array['space','case_source','currency','claim_amount','title','created_by','tracking_snapshot','submitted_by','submitted_at','approved_at','registered_at','registered_reference','closed_at','close_reason','reopened_at','reopen_reason'] from dispute_case t
 union all select 'extraction',id::text,to_jsonb(t) from extraction t
 union all select 'tariff_version',id::text,to_jsonb(t)-array['evidence_required','status','revision_no','supersedes_id','route','service','currency','submitted_by','submitted_at','reviewed_by','reviewed_at','returned_by','returned_at','return_reason','withdrawn_by','withdrawn_at'] from tariff_version t
 union all select 'tariff_candidate',id::text,to_jsonb(t)-array['source_bytes','source_filename'] from tariff_candidate t
 union all select 'claim_registration',space||':'||fingerprint,to_jsonb(t) from claim_registration t
 union all select 'carrier_decision',case_id::text,to_jsonb(t) from carrier_decision t
 union all select 'refund_entry',id::text,to_jsonb(t) from refund_entry t
 union all select 'audit_event',id::text,to_jsonb(t) from audit_event t
 union all select 'organization',space,to_jsonb(t) from organization t
 union all select 'membership',space||':'||username,to_jsonb(t) from membership t
), fingerprints as (
 select relation,identity,encode(sha256(convert_to(payload::text,'UTF8')),'hex') as digest from snapshots
)
select relation,count(*),encode(sha256(convert_to(string_agg(digest,'' order by identity),'UTF8')),'hex')
from fingerprints group by relation order by relation;
