-- V3-03-B：identity 服务独立迁移历史 V1。
-- 身份目录成为唯一可写权威；表结构、函数语义与 RLS 策略来自过渡单体
-- V1（app_user）、V2（enabled/space）、V3（organization/membership/invitation）、
-- V10（身份目录函数与策略）、V50（revocationEpoch）。
-- 不复制 dataset/audit_run/case 等业务表，也不保留任何跨域 FK 或历史迁移历史。

create table app_user (
 username varchar(80) primary key,
 password_hash text not null,
 role varchar(20) not null,
 enabled boolean not null default true,
 space varchar(100) not null default 'team'
);
create table organization (
 space varchar(100) primary key,
 name varchar(80) not null,
 created_by varchar(80) not null references app_user(username),
 created_at timestamptz not null default now()
);
create table membership (
 space varchar(100) references organization(space),
 username varchar(80) references app_user(username),
 role varchar(20) not null check(role in ('MANAGER','LOGISTICS','REVIEWER','CASHIER','VIEWER')),
 primary key(space,username)
);
create index membership_user on membership(username);
create table invitation (
 digest char(64) primary key,
 space varchar(100) not null references organization(space),
 recipient varchar(80) not null references app_user(username),
 role varchar(20) not null check(role in ('LOGISTICS','REVIEWER','CASHIER','VIEWER')),
 expires_at timestamptz not null,
 used_at timestamptz
);
create table identity_revocation_epoch (
 actor varchar(80) primary key,
 epoch bigint not null check(epoch>=1),
 fingerprint char(64) not null,
 updated_at timestamptz not null default now()
);
-- 目录写操作幂等：同 key 同请求摘要返回同结果，不重复建账号/邀请/成员。
create table identity_idempotency (
 idem_key varchar(80) primary key,
 request_digest char(64) not null,
 response jsonb not null,
 created_at timestamptz not null default now()
);
alter table identity_idempotency enable row level security;
create policy identity_idempotency_control on identity_idempotency for all using(true) with check(true);

create table audit_event (
 id bigserial primary key,
 actor varchar(80) not null,
 action varchar(50) not null,
 resource_id varchar(160) not null,
 detail jsonb not null default '{}'::jsonb,
 space varchar(100),
 created_at timestamptz not null default now()
);
create index event_resource_idx on audit_event(resource_id,id);
create index event_space_idx on audit_event(space,id);

-- 身份目录只经 security definer 函数读取：运行账号不拥有目录表，也不得越过策略。
create function audit_identity_space(actor text,requested_space text,requested_role text)
returns table(space varchar) language sql stable security definer set search_path=public,pg_temp as $$
 select case when requested_space is null then u.space else m.space end
 from app_user u left join membership m on m.username=u.username and m.space=requested_space and m.role=requested_role
 where u.username=actor and u.enabled and (requested_space is null or m.space is not null)
$$;
create function audit_login(actor text) returns table(password_hash text,role varchar,enabled boolean)
language sql stable security definer set search_path=public,pg_temp as $$
 select password_hash,role,enabled from app_user where username=actor
$$;
create function audit_platform_admin(actor text) returns boolean language sql stable security definer set search_path=public,pg_temp as $$
 select exists(select 1 from app_user where username=actor and enabled and role='ADMIN')
$$;
create function audit_member_role(actor text,tenant text) returns text language sql stable security definer set search_path=public,pg_temp as $$
 select m.role from membership m join app_user u using(username) where m.username=actor and m.space=tenant and u.enabled
$$;
create function audit_initial_manager(actor text,tenant text) returns boolean language sql stable security definer set search_path=public,pg_temp as $$
 select exists(select 1 from organization where space=tenant and created_by=actor)
   and not exists(select 1 from membership where space=tenant)
$$;
create function audit_invitation_consumed(actor text,tenant text,assigned_role text) returns boolean language sql stable security definer set search_path=public,pg_temp as $$
 select exists(select 1 from invitation where space=tenant and recipient=actor and role=assigned_role
   and used_at=transaction_timestamp() and expires_at>now())
$$;
create function audit_account_invitable(recipient_name text,tenant text) returns boolean language sql stable security definer set search_path=public,pg_temp as $$
 select audit_member_role(current_setting('audit.actor',true),tenant)='MANAGER'
   and exists(select 1 from app_user where username=recipient_name and enabled)
   and not exists(select 1 from membership where username=recipient_name and space=tenant)
$$;
create function audit_register_account(account text,password_digest text) returns integer language plpgsql security definer set search_path=public,pg_temp as $$
declare inserted integer;
begin
 if account !~ '^[[:alnum:]_]{3,32}$' or lower(account) in ('admin','reviewer','viewer')
   or password_digest !~ '^\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}$' then
   raise check_violation using message='账号或密码摘要格式无效';
 end if;
 insert into app_user(username,password_hash,role,space) values(account,password_digest,'OWNER','user:'||account)
   on conflict(username) do nothing;
 get diagnostics inserted=row_count;
 return inserted;
end $$;

alter table app_user enable row level security;
create policy account_lookup on app_user for select using(username=current_setting('audit.actor',true) or audit_platform_admin(current_setting('audit.actor',true)));
create policy account_admin_update on app_user for update using(audit_platform_admin(current_setting('audit.actor',true))) with check(audit_platform_admin(current_setting('audit.actor',true)));

alter table membership enable row level security;
create policy membership_lookup on membership for select using(username=current_setting('audit.actor',true) or audit_member_role(current_setting('audit.actor',true),space)='MANAGER');
create policy membership_insert on membership for insert with check(
 audit_member_role(current_setting('audit.actor',true),space)='MANAGER'
 or (username=current_setting('audit.actor',true) and role='MANAGER' and audit_initial_manager(username,space))
 or (username=current_setting('audit.actor',true) and audit_invitation_consumed(username,space,role)));
create policy membership_update on membership for update using(audit_member_role(current_setting('audit.actor',true),space)='MANAGER') with check(audit_member_role(current_setting('audit.actor',true),space)='MANAGER');
create policy membership_delete on membership for delete using(audit_member_role(current_setting('audit.actor',true),space)='MANAGER');

alter table organization enable row level security;
create policy organization_lookup on organization for select using(audit_member_role(current_setting('audit.actor',true),space) is not null);
create policy organization_create on organization for insert with check(created_by=current_setting('audit.actor',true));
create policy organization_update on organization for update using(audit_member_role(current_setting('audit.actor',true),space)='MANAGER') with check(audit_member_role(current_setting('audit.actor',true),space)='MANAGER');

alter table invitation enable row level security;
create policy invitation_lookup on invitation for select using(recipient=current_setting('audit.actor',true) or audit_member_role(current_setting('audit.actor',true),space)='MANAGER');
create policy invitation_create on invitation for insert with check(audit_member_role(current_setting('audit.actor',true),space)='MANAGER');
create policy invitation_update on invitation for update using(recipient=current_setting('audit.actor',true) or audit_member_role(current_setting('audit.actor',true),space)='MANAGER') with check(recipient=current_setting('audit.actor',true) or audit_member_role(current_setting('audit.actor',true),space)='MANAGER');

-- 撤权序号服务表：跨空间按 actor 单调，只由 verify 维护。
alter table identity_revocation_epoch enable row level security;
create policy authority_epoch_control on identity_revocation_epoch for all using(true) with check(true);

-- 本域审计：与业务写同事务；按空间隔离，个人空间以 user:<name> 作为 space。
alter table audit_event enable row level security;
alter table audit_event force row level security;
create policy audit_event_space on audit_event using(space is null or space=nullif(current_setting('audit.tenant',true),''))
 with check(space is null or space=nullif(current_setting('audit.tenant',true),''));

revoke all on function audit_identity_space(text,text,text),audit_login(text),audit_platform_admin(text),audit_member_role(text,text),
 audit_initial_manager(text,text),audit_invitation_consumed(text,text,text),audit_account_invitable(text,text),audit_register_account(text,text) from public;

comment on table app_user is '身份唯一权威：密码哈希原样迁移，不重置、不复制到业务库';
comment on table identity_revocation_epoch is '撤权序号：授权指纹变化时按 actor 单调递增，仅由 /internal/identity/verify 维护';
