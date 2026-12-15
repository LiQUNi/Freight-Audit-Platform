-- Corrections append revisions or reversals. Confirmation flags are separate
-- from immutable charge values and their source identity.
create function audit_charge_facts_immutable() returns trigger language plpgsql as $$
begin
 if (to_jsonb(old)-'confirmed') is distinct from (to_jsonb(new)-'confirmed') then
   raise check_violation using message='收费原始值不可覆盖，请创建更正修订';
 end if;
 return new;
end $$;
create trigger charge_facts_immutable before update on charge_revision for each row execute function audit_charge_facts_immutable();
create trigger charge_revision_delete before delete on charge_revision for each row execute function audit_reject_source_mutation();
create trigger shipment_revision_immutable before update or delete on parcel_shipment_revision for each row execute function audit_reject_source_mutation();
create trigger expected_charge_immutable before update or delete on expected_charge for each row execute function audit_reject_source_mutation();
create trigger charge_assessment_immutable before update or delete on charge_assessment for each row execute function audit_reject_source_mutation();
create trigger charge_finding_immutable before update or delete on charge_finding for each row execute function audit_reject_source_mutation();
create trigger legacy_case_mapping_immutable before update or delete on legacy_case_mapping for each row execute function audit_reject_source_mutation();
create trigger refund_entry_immutable before update or delete on refund_entry for each row execute function audit_reject_source_mutation();
create trigger carrier_decision_immutable before update or delete on carrier_decision for each row execute function audit_reject_source_mutation();
