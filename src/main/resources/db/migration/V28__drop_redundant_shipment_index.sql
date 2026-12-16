-- P1: the covering rating index has the same leading columns, so the narrower index
-- only adds write cost to every imported shipment revision.
drop index if exists parcel_shipment_input;
