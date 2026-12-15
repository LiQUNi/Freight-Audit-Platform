-- Authentication and membership discovery expose only explicit lookup functions.
-- Identity owners can service those functions; runtime has neither ownership nor bypass.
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

revoke all on function audit_identity_space(text,text,text),audit_login(text),audit_platform_admin(text),audit_member_role(text,text),
 audit_initial_manager(text,text),audit_invitation_consumed(text,text,text),audit_account_invitable(text,text),audit_register_account(text,text) from public;
