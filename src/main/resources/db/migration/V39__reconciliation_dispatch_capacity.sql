-- Short scheduler coordination; never held while rating or waiting on a network.
create table reconciliation_dispatch_capacity(space varchar(64) primary key);
alter table reconciliation_dispatch_capacity enable row level security;
alter table reconciliation_dispatch_capacity force row level security;
create policy reconciliation_dispatch_capacity_tenant on reconciliation_dispatch_capacity
 using(space=current_setting('audit.tenant',true)) with check(space=current_setting('audit.tenant',true));

create function audit_lock_dispatch_capacity(requested_space text) returns void
language plpgsql security definer set search_path=public,pg_temp set lock_timeout='500ms' as $$
begin
 if nullif(current_setting('audit.tenant',true),'') is distinct from requested_space then
  raise insufficient_privilege using message='调度空间与已验证身份不符';
 end if;
 insert into reconciliation_dispatch_capacity(space) values(requested_space) on conflict do nothing;
 perform 1 from reconciliation_dispatch_capacity where space=requested_space for update nowait;
exception when lock_not_available then
 raise exception using errcode='P0207',message='当前工作空间正在提交复算，请稍后重试';
end $$;
revoke all on function audit_lock_dispatch_capacity(text) from public;
