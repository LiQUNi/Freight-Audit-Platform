-- P2: detail paging orders by the normalized tracking of the input revision itself, so a
-- page no longer joins parcel_shipment and sorts the whole input on every request.
alter table parcel_shipment_revision add column if not exists tracking_normalized varchar(120);
-- The source-document trigger blocks normal updates; this one-time backfill is the
-- migration that introduces the column, so its own triggers are disabled for the copy.
alter table parcel_shipment_revision disable trigger user;
update parcel_shipment_revision v set tracking_normalized=s.tracking_normalized
 from parcel_shipment s
 where s.space=v.space and s.id=v.shipment_id and v.tracking_normalized is null;
alter table parcel_shipment_revision enable trigger user;
alter table parcel_shipment_revision alter column tracking_normalized set not null;
create index parcel_shipment_revision_tracking
 on parcel_shipment_revision(space,input_revision_id,tracking_normalized);
