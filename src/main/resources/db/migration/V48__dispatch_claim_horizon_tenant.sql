-- A run lease owner and a dispatch claim owner are different identities; align the horizon
-- for the current tenant's active RUNNING run without requiring equal owner names.
create or replace function audit_align_reconciliation_dispatch_claim(requested_run uuid, requested_lease_seconds integer)
returns boolean language plpgsql security definer
set search_path=public,pg_temp as $$
declare target_space varchar;
begin
 if requested_run is null or requested_lease_seconds is null or requested_lease_seconds not between 1 and 86400 then
  raise invalid_parameter_value using message='租约参数无效';
 end if;
 select r.space into target_space from audit_run r
  where r.id=requested_run and r.status='RUNNING'
   and r.space=nullif(current_setting('audit.tenant',true),'');
 if target_space is null then return false; end if;
 update reconciliation_dispatch d
  set claim_until=clock_timestamp()+(requested_lease_seconds*interval '1 second')+interval '5 seconds',updated_at=now()
  where d.space=target_space and d.run_id=requested_run and d.state='CLAIMED';
 return found;
end $$;
revoke all on function audit_align_reconciliation_dispatch_claim(uuid,integer) from public;
