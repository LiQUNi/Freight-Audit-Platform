-- Detail pages and rating chunks confirm that a charge revision belongs to the input by
-- probing input_charge from the charge side. The primary key leads with input_revision_id,
-- so without this reverse key PostgreSQL scans the whole input (100k rows) per page request.
create index if not exists input_charge_revision
    on input_charge(space, charge_revision_id) include (input_revision_id);
