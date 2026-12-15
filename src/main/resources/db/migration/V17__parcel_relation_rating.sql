-- D02: relation-based input and deterministic recalculation.
-- Shipment facts keep the explicit published contract version that rated them.
-- Legacy rows stay without a version; the rating result is never implicit.
alter table parcel_shipment_revision add column tariff_version_id uuid;
alter table parcel_shipment_revision add foreign key(space,tariff_version_id) references tariff_version(space,id);
create index parcel_shipment_contract on parcel_shipment_revision(space,tariff_version_id);

-- A recalculation run is tied to exactly one confirmed input revision.
alter table audit_run add column input_revision_id uuid;
alter table audit_run add foreign key(space,input_revision_id) references parcel_input_revision(space,id);
create index audit_run_input on audit_run(space,input_revision_id);

-- One assessment per charge line per run; missing-base findings have no line.
create unique index charge_assessment_once on charge_assessment(space,run_id,charge_revision_id)
 where charge_revision_id is not null;
create index expected_charge_run on expected_charge(space,run_id);
