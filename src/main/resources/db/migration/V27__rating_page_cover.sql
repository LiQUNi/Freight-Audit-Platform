-- P1: a rating chunk reads its facts from the index only, and contract terms are
-- resolved once per chunk instead of joining the tariff text for every shipment.
create index parcel_shipment_rating on parcel_shipment_revision(space,input_revision_id,shipment_id)
 include (id,status,remote_authorized,scale_grams,length_cm,width_cm,height_cm,tariff_version_id);
