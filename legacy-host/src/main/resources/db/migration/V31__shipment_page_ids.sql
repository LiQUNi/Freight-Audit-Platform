-- P2 paging: deep offsets walked the tracking index and fetched each heap row before
-- discarding it. A covering id list lets the page slice stay index-only.
create index if not exists parcel_shipment_page_ids on parcel_shipment_revision(space,input_revision_id,tracking_normalized)
    include(id);
