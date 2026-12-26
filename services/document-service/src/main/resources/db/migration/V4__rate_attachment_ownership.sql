-- V3-02-D / 02-09：合同版本归属迁到 audit 的 tariff_version_attachment；document
-- 附件表不再保存 version_id，也不承担按版本去重（由 audit 归属表完成）。
drop index if exists tariff_rate_attachment_content;
alter table tariff_rate_attachment drop column version_id;
