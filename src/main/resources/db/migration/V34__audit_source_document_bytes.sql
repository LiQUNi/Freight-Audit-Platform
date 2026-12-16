-- Instance-wide original bytes for the storage budget. Row level security hides other
-- tenants from the caller, so the total is computed by a definer function like the backlog counter.
create function audit_source_document_bytes() returns bigint language sql security definer
 stable set search_path=public,pg_temp as $$
  select coalesce(sum(byte_size),0)::bigint from source_document
$$;
revoke all on function audit_source_document_bytes() from public;
