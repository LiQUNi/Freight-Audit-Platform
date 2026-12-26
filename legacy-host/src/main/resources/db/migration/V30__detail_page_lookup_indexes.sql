-- P2 detail page: the page query itself is indexed, but the per-page adjustment lookup,
-- expected-charge assessments and used-contract list still scanned the whole tenant.
create index if not exists charge_adjustment_shipment on charge_adjustment(space,shipment_id);
create index if not exists charge_line_external on charge_line(space,external_line_id) where external_line_id is not null;
create index if not exists assessment_expected on charge_assessment(space,run_id,expected_charge_id)
    where expected_charge_id is not null;
