-- S02-A: the database retains the calculation dependency identity. The guard is
-- shared by every SQL writer, including the CSV and reviewed bill paths.
alter table audit_run add column input_manifest jsonb;
alter table audit_run add column request_actor varchar(80);
alter table audit_run add column request_organization_role varchar(30);
alter table audit_run add column request_kind varchar(30)
 check(request_kind in ('IMPORT','BILL_CONFIRM','RECALCULATE','ADJUST_CONFIRM','ADJUST_REJECT','DUPLICATE_REVIEW','RESUME'));
alter table audit_run add constraint audit_run_manifest_shape check(input_manifest is null or coalesce(
 (jsonb_typeof(input_manifest)='object' and input_manifest->>'version'='1'
  and jsonb_typeof(input_manifest->'resources')='array'
  and input_manifest->>'digest' ~ '^[0-9a-f]{64}$'),false));
create index audit_run_manifest_resources on audit_run using gin((input_manifest->'resources'))
 where input_revision_id is not null and status in ('QUEUED','RUNNING');
-- Tuple locks do not consume one shared advisory-lock entry for every shipment.
-- Rows are coordination metadata, not task state or monetary authority.
create table reconciliation_resource_lock(
 space varchar(100) not null,resource_key varchar(1024) not null,
 primary key(space,resource_key)
);
alter table reconciliation_resource_lock enable row level security;
alter table reconciliation_resource_lock force row level security;
create policy tenant_boundary on reconciliation_resource_lock
 using(space=nullif(current_setting('audit.tenant',true),''))
 with check(space=nullif(current_setting('audit.tenant',true),''));

-- SECURITY INVOKER: existing tenant RLS remains in force. No directory or
-- arbitrary cross-tenant lookup is added. Only identities/hashes are retained.
create function audit_reconciliation_manifest(tenant text,input_id uuid) returns jsonb
language sql stable set search_path=public,pg_temp as $$
 with v as materialized (
  select * from parcel_shipment_revision where space=tenant and input_revision_id=input_id
 ), charges as materialized (
  select c.* from charge_revision c where c.space=tenant and
   (c.shipment_id in (select shipment_id from v) or exists(select 1 from input_charge i
    where i.space=c.space and i.input_revision_id=input_id and i.charge_revision_id=c.id))
 ), adjustments as materialized (
  select a.* from charge_adjustment a
  join charge_revision s on s.space=a.space and s.id=a.source_revision_id
  join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
  join carrier_statement st on st.space=sl.space and st.id=sl.statement_id
  where a.space=tenant and (a.shipment_id in(select shipment_id from v)
   or s.shipment_id in(select shipment_id from v)
   or exists(select 1 from carrier_statement rst
    join charge_line rl on rl.space=rst.space and rl.statement_id=rst.id
    join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id
    where rst.space=a.space and rst.carrier=st.carrier
     and rst.statement_number=coalesce(a.reference_statement,st.statement_number)
     and rl.external_line_id=a.reference_line and rc.line_kind='ORIGINAL'
     and rc.shipment_id in(select shipment_id from v)))
 ), relevant as materialized (
  select * from charges union
  select c.* from charge_revision c where c.space=tenant and c.id in
   (select source_revision_id from adjustments union select target_revision_id from adjustments)
 ), lines as materialized (
  select l.*,st.carrier,st.statement_number from charge_line l
  join carrier_statement st on st.space=l.space and st.id=l.statement_id
  where l.space=tenant and l.id in(select charge_line_id from relevant)
 ), reviews as materialized (
  select d.* from charge_duplicate_review d where d.space=tenant
   and d.charge_line_id in(select charge_line_id from relevant)
 ), tariffs as materialized (
  select t.* from tariff_version t where t.space=tenant and (t.id in(select tariff_version_id from v)
   or (t.status='PUBLISHED' and exists(select 1 from parcel_input_revision i
    where i.space=t.space and i.id=input_id and i.carrier=t.carrier and i.contract_number=t.contract)))
 ), facts as (
  select jsonb_build_object(
   'input',(select jsonb_build_array(i.id,i.dataset_id,i.carrier,i.contract_number,d.sha256)
    from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id
    where i.space=tenant and i.id=input_id),
   'shipments',(select coalesce(jsonb_agg(to_jsonb(v) order by id),'[]') from v),
   'charges',(select coalesce(jsonb_agg(to_jsonb(c) order by id),'[]') from relevant c),
   'lines',(select coalesce(jsonb_agg(to_jsonb(l) order by id),'[]') from lines l),
   'adjustments',(select coalesce(jsonb_agg(to_jsonb(a) order by id),'[]') from adjustments a),
   'reviews',(select coalesce(jsonb_agg(to_jsonb(d) order by id),'[]') from reviews d),
   'tariffs',(select coalesce(jsonb_agg(jsonb_build_array(id,status,start_date,end_date,terms) order by id),'[]') from tariffs)
  ) as value
 ), resource_keys as (
  select 'I:'||input_id as key
  union select 'S:'||shipment_id from v
  union select 'B:'||jsonb_build_array(carrier,statement_number,external_line_id)::text from lines
  union select 'C:'||jsonb_build_array(i.carrier,i.contract_number)::text from parcel_input_revision i
   where i.space=tenant and i.id=input_id
  union select 'C:'||jsonb_build_array(carrier,contract)::text from tariffs
  union select 'B:'||jsonb_build_array(st.carrier,coalesce(a.reference_statement,st.statement_number),a.reference_line)::text
   from adjustments a join charge_revision s on s.space=a.space and s.id=a.source_revision_id
   join charge_line l on l.space=s.space and l.id=s.charge_line_id
   join carrier_statement st on st.space=l.space and st.id=l.statement_id
 ), identities as (
  select jsonb_build_object(
   'shipments',(select coalesce(jsonb_agg(id order by id),'[]') from v),
   'charges',(select coalesce(jsonb_agg(jsonb_build_array(id,revision) order by id),'[]') from relevant),
   'adjustments',(select coalesce(jsonb_agg(jsonb_build_array(id,version,source_revision_id,target_revision_id) order by id),'[]') from adjustments),
   'reviews',(select coalesce(jsonb_agg(jsonb_build_array(id,version) order by id),'[]') from reviews),
   'tariffs',(select coalesce(jsonb_agg(id order by id),'[]') from tariffs)) as value
 )
 select jsonb_build_object('version',1,'digest',encode(sha256(convert_to(f.value::text,'UTF8')),'hex'),
  'identities',i.value,'resources',(select jsonb_agg(key order by key) from resource_keys))
 from facts f cross join identities i
$$;

create function audit_lock_reconciliation_resources(tenant text,resources jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
declare previous_timeout text:=current_setting('lock_timeout');
begin
 -- A runtime caller must have this tenant context. The migration owner alone
 -- may seed synthetic facts without a request context; no business data is read.
 if current_setting('audit.tenant',true) is distinct from tenant and not exists(
  select 1 from pg_class c join pg_roles r on r.oid=c.relowner
  where c.oid='public.reconciliation_resource_lock'::regclass and r.rolname=session_user) then
  raise insufficient_privilege using message='资源锁缺少已验证租户上下文';
 end if;
 perform set_config('lock_timeout','500ms',true);
 begin
  insert into reconciliation_resource_lock(space,resource_key)
   select tenant,value from jsonb_array_elements_text(resources)
   group by value order by value on conflict do nothing;
  perform l.resource_key from reconciliation_resource_lock l
   where l.space=tenant and l.resource_key in(select jsonb_array_elements_text(resources))
   order by l.resource_key for update nowait;
 exception when lock_not_available then
  perform set_config('lock_timeout',previous_timeout,true);
  raise exception using errcode='P0206',message='相关源事实正在更新或复算，请稍后重试';
 end;
 perform set_config('lock_timeout',previous_timeout,true);
end $$;
revoke all on function audit_lock_reconciliation_resources(text,jsonb) from public;

create function audit_assert_reconciliation_writable(tenant text,resources jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
begin
 if jsonb_array_length(resources)=0 then return; end if;
 -- The lock helper validates the caller's tenant before any task status read.
 -- Restricted contract roles need this yes/no guard, never SELECT on audit_run.
 perform audit_lock_reconciliation_resources(tenant,resources);
 if exists(select 1 from audit_run r where r.space=tenant and r.input_revision_id is not null
  and r.status in ('QUEUED','RUNNING') and (r.input_manifest->'resources') ?|
   array(select jsonb_array_elements_text(resources))) then
  raise exception using errcode='P0206',message='相关输入正在复算，请待完成或取消后重试';
 end if;
end $$;
revoke all on function audit_assert_reconciliation_writable(text,jsonb) from public;

-- Resource derivation also covers an unassigned adjustment's business reference;
-- it must conflict with an original even when its source shipment is unknown.
create function audit_reconciliation_source_resources(kind text,row_data jsonb) returns jsonb
language plpgsql stable set search_path=public,pg_temp as $$
declare tenant text:=row_data->>'space'; keys jsonb:='[]'; ids uuid[]; extra jsonb;
begin
 if kind in ('parcel_shipment_revision','input_charge') then
  return jsonb_build_array('I:'||(row_data->>'input_revision_id'));
 elsif kind='parcel_input_revision' then
  return jsonb_build_array('I:'||(row_data->>'id'));
 elsif kind='dataset' then
  select coalesce(jsonb_agg('I:'||i.id),'[]') into extra from parcel_input_revision i
   where i.space=tenant and i.dataset_id=(row_data->>'id')::uuid;
  return extra;
 elsif kind='parcel_shipment' then
  return jsonb_build_array('S:'||(row_data->>'id'));
 elsif kind='tariff_version' then
  if row_data->>'status' in ('PUBLISHED','WITHDRAWN') then
   return jsonb_build_array('C:'||jsonb_build_array(row_data->>'carrier',row_data->>'contract')::text);
  end if;
  return keys;
 elsif kind='charge_revision' then
  ids:=array[(row_data->>'charge_line_id')::uuid];
  if row_data->>'shipment_id' is not null then
   keys:=jsonb_build_array('S:'||(row_data->>'shipment_id'));
  end if;
 elsif kind='charge_duplicate_review' then
  ids:=array[(row_data->>'charge_line_id')::uuid,(row_data->>'canonical_line_id')::uuid];
 elsif kind='charge_line' then
  select jsonb_build_array('B:'||jsonb_build_array(st.carrier,st.statement_number,row_data->>'external_line_id')::text)
   into extra from carrier_statement st where st.space=tenant and st.id=(row_data->>'statement_id')::uuid;
  return coalesce(extra,keys);
 elsif kind='carrier_statement' then
  select coalesce(jsonb_agg('B:'||jsonb_build_array(row_data->>'carrier',row_data->>'statement_number',l.external_line_id)::text),'[]')
   into extra from charge_line l where l.space=tenant and l.statement_id=(row_data->>'id')::uuid;
  return extra;
 elsif kind='charge_adjustment' then
  select array_agg(c.charge_line_id) into ids from charge_revision c where c.space=tenant
   and c.id in ((row_data->>'source_revision_id')::uuid,(row_data->>'target_revision_id')::uuid);
  if row_data->>'shipment_id' is not null then
   keys:=jsonb_build_array('S:'||(row_data->>'shipment_id'));
  end if;
  select jsonb_build_array('B:'||jsonb_build_array(st.carrier,coalesce(row_data->>'reference_statement',st.statement_number),row_data->>'reference_line')::text)
   into extra from charge_revision c join charge_line l on l.space=c.space and l.id=c.charge_line_id
   join carrier_statement st on st.space=l.space and st.id=l.statement_id
   where c.space=tenant and c.id=(row_data->>'source_revision_id')::uuid;
  keys:=keys||coalesce(extra,'[]');
 end if;
 select coalesce(jsonb_agg('B:'||jsonb_build_array(st.carrier,st.statement_number,l.external_line_id)::text),'[]')
  into extra from charge_line l join carrier_statement st on st.space=l.space and st.id=l.statement_id
  where l.space=tenant and l.id=any(ids);
 return keys||extra;
end
$$;

create function audit_reconciliation_source_guard() returns trigger language plpgsql
set search_path=public,pg_temp as $$
declare changed jsonb; tenant text; resources jsonb;
begin
 if tg_op='UPDATE' and tg_table_name='parcel_input_revision' then
  select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n join old_rows o using(space,id)
   where (to_jsonb(n)-array['status','published_at','published_run_id','version'])
    is distinct from (to_jsonb(o)-array['status','published_at','published_run_id','version']);
 elsif tg_op='UPDATE' and tg_table_name='dataset' then
  select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n join old_rows o using(space,id)
   where (n.sha256,n.kind,n.body) is distinct from (o.sha256,o.kind,o.body);
 else
 if tg_op='INSERT' then select coalesce(jsonb_agg(to_jsonb(n)),'[]') into changed from new_rows n;
 elsif tg_op='DELETE' then select coalesce(jsonb_agg(to_jsonb(o)),'[]') into changed from old_rows o;
 else select coalesce(jsonb_agg(j),'[]') into changed from (
  select to_jsonb(n) j from new_rows n union all select to_jsonb(o) from old_rows o) both_versions;
 end if;
 end if;
 for tenant in select distinct j->>'space' from jsonb_array_elements(changed) j order by 1 loop
  select coalesce(jsonb_agg(distinct key order by key),'[]') into resources
   from jsonb_array_elements(changed) j
   cross join lateral jsonb_array_elements_text(audit_reconciliation_source_resources(tg_table_name,j)) key
   where j->>'space'=tenant;
  perform audit_assert_reconciliation_writable(tenant,resources);
 end loop;
 return null;
end $$;

do $$
declare relation text;
begin
 foreach relation in array array['charge_revision','charge_adjustment','charge_duplicate_review',
  'input_charge','parcel_shipment_revision','parcel_shipment','charge_line','carrier_statement','tariff_version',
  'parcel_input_revision','dataset'] loop
  execute format('create trigger reconciliation_source_insert after insert on %I referencing new table as new_rows for each statement execute function audit_reconciliation_source_guard()',relation);
  execute format('create trigger reconciliation_source_update after update on %I referencing old table as old_rows new table as new_rows for each statement execute function audit_reconciliation_source_guard()',relation);
  execute format('create trigger reconciliation_source_delete after delete on %I referencing old table as old_rows for each statement execute function audit_reconciliation_source_guard()',relation);
 end loop;
end $$;

create function audit_reconciliation_manifest_guard() returns trigger language plpgsql as $$
begin
 if old.input_manifest is not null and new.input_manifest is distinct from old.input_manifest then
  raise check_violation using message='复算输入清单已固定，请创建新复算任务';
 end if;
 return new;
end $$;
create trigger reconciliation_manifest_immutable before update on audit_run
 for each row execute function audit_reconciliation_manifest_guard();
