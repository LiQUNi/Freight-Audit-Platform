-- V3-02-D / 02-09：费率附件归属迁到 audit 关联表，解除 document 附件对合同版本的
-- 反向依赖（data-ownership §3.2/§5）。附件原件、解析行在此后由 document 拥有；本迁移
-- 只建立归属关系并保留历史行，不复制数据、不切换写者（复制与切换在 D 的隔离演练执行）。
create table tariff_version_attachment(
 space varchar(100) not null,version_id uuid not null,attachment_id uuid not null,
 content_sha256 char(64) not null,
 created_at timestamptz not null default now(),
 primary key(space,version_id,attachment_id),
 foreign key(space,version_id) references tariff_version(space,id)
);
-- 同一合同版本内同一内容只收一次；内容 SHA 是 audit 侧的只读快照，用于跨库后仍可
-- 在本地完成去重，无需查询 document。
create unique index tariff_version_attachment_content on tariff_version_attachment(space,version_id,content_sha256);
alter table tariff_version_attachment enable row level security;
alter table tariff_version_attachment force row level security;
create policy tenant_boundary on tariff_version_attachment using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- 按空间回填，使 FORCE RLS 在迁移账号（可能是非超级用户 owner）下仍可写入。
do $$
declare current_space text;
begin
 for current_space in select distinct space from tariff_rate_attachment loop
  perform set_config('audit.tenant',current_space,true);
  insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256,created_at)
   select space,version_id,id,sha256,created_at from tariff_rate_attachment where space=current_space;
 end loop;
 perform set_config('audit.tenant','',true);
end $$;

-- 映射可写性只依赖归属关系与合同状态，不再读取 document 附件的版本列。
create or replace function audit_rate_mapping_guard() returns trigger language plpgsql as $$
declare editable boolean;
begin
 select v.status in ('DRAFT','RETURNED','IN_REVIEW') into editable
  from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id
  where l.space=case when tg_op='DELETE' then old.space else new.space end
    and l.attachment_id=case when tg_op='DELETE' then old.attachment_id else new.attachment_id end;
 if editable is not true then raise check_violation using message='合同已发布或撤回，费率映射不可改写'; end if;
 return case when tg_op='DELETE' then old else new end;
end $$;

-- 去重键与归属列搬走后，附件表不再持有 version_id。外键名称由数据库生成，
-- 逐条按引用目标删除，避免依赖具体命名。
do $$
declare constraint_name text;
begin
 for constraint_name in
  select conname from pg_constraint
   where conrelid='tariff_rate_attachment'::regclass and contype='f' and confrelid='tariff_version'::regclass
 loop
  execute format('alter table tariff_rate_attachment drop constraint %I',constraint_name);
 end loop;
end $$;
drop index if exists tariff_rate_attachment_content;
alter table tariff_rate_attachment drop column version_id;

-- 映射引用附件行改为受控引用：写入时由 TariffRateAttachmentRepository 经 document 读取
-- 校验存在与租户，行本身不可变，因此删除本地复合外键不失去“所引行存在”的保证。
do $$
declare constraint_name text;
begin
 for constraint_name in
  select conname from pg_constraint
   where conrelid='tariff_rate_mapping'::regclass and contype='f' and confrelid='tariff_rate_row'::regclass
 loop
  execute format('alter table tariff_rate_mapping drop constraint %I',constraint_name);
 end loop;
end $$;
