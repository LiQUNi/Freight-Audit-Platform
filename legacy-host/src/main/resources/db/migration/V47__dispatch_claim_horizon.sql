-- Align a live dispatch claim horizon with the configured run lease without granting the runtime role
-- direct DML on scheduling tables. Only the current tenant's active lease owner may extend its claim.
create or replace function audit_align_reconciliation_dispatch_claim(requested_run uuid, requested_lease_seconds integer)
returns boolean language plpgsql security definer
set search_path=public,pg_temp as $$
declare target_space varchar;
begin
 if requested_run is null or requested_lease_seconds is null or requested_lease_seconds not between 1 and 86400 then
  raise invalid_parameter_value using message='租约参数无效';
 end if;
 select r.space into target_space from audit_run r
  where r.id=requested_run and r.space=nullif(current_setting('audit.tenant',true),'');
 if target_space is null then return false; end if;
 update reconciliation_dispatch d
  set claim_until=clock_timestamp()+(requested_lease_seconds*interval '1 second')+interval '5 seconds',updated_at=now()
  where d.space=target_space and d.run_id=requested_run and d.state='CLAIMED'
   and exists(select 1 from audit_run r where r.space=d.space and r.id=d.run_id
     and r.status='RUNNING' and r.lease_owner=d.claim_owner);
 return found;
end $$;
revoke all on function audit_align_reconciliation_dispatch_claim(uuid,integer) from public;
