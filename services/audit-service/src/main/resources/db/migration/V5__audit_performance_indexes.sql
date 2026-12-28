-- V3-06-C：补齐宿主 V26/V27/V30/V32/V33 的性能索引。
-- 100k 票分块复算按 shipment 取收费行、按 charge_revision 反查 input_charge；
-- 缺少这些索引时每块退化为全表扫描（O(n²)），单体 2.5 分钟退化为 29 分钟/轮。
create index if not exists charge_revision_shipment on charge_revision(space,shipment_id);
create index if not exists parcel_shipment_rating on parcel_shipment_revision(space,input_revision_id,shipment_id)
 include (id,status,remote_authorized,scale_grams,length_cm,width_cm,height_cm,tariff_version_id);
create index if not exists charge_adjustment_shipment on charge_adjustment(space,shipment_id);
create index if not exists charge_line_external on charge_line(space,external_line_id) where external_line_id is not null;
create index if not exists assessment_expected on charge_assessment(space,run_id,expected_charge_id)
 where expected_charge_id is not null;
create index if not exists charge_finding_assessment on charge_finding(space,assessment_id);
create index if not exists input_charge_revision on input_charge(space,charge_revision_id)
 include (input_revision_id);
