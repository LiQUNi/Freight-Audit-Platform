-- Immutable query fields avoid re-reading and hashing source evidence on every page.
-- The original result and its source evidence remain unchanged.
alter table shipment_result
 add column queue_body jsonb generated always as (body-'evidence') stored,
 add column claim_fingerprint text generated always as (claim_key(body)) stored,
 add column queue_invoice text generated always as (coalesce(nullif(body#>>'{evidence,primaryInvoice}',''),body#>>'{evidence,billedLines,0,statementId}','')) stored,
 add column queue_carrier text generated always as (coalesce(body->>'carrier','')) stored,
 add column queue_channel text generated always as (coalesce(body->>'channel','')) stored,
 add column queue_date text generated always as (coalesce(body->>'scanDate','')) stored,
 add column queue_quality_ok boolean generated always as (jsonb_array_length(coalesce(body->'qualityIssues','[]'::jsonb))=0) stored;
