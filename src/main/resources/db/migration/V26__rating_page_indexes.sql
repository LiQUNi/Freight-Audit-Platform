-- P1: rating reads the charges of one 500-shipment page through shipment_id.
-- Without this index the per-chunk query scans every charge of the input.
create index charge_revision_shipment on charge_revision(space,shipment_id);
