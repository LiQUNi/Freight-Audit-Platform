-- Global (non-tenant) control marker for shared model quota UTC-day initialization.
-- Detects Redis data loss for the current UTC day; contains no tenant, user, IP or session data.
create table audit_quota_day (
    day date primary key,
    epoch text not null check (length(epoch) between 16 and 64),
    created_at timestamptz not null default now()
);
alter table audit_quota_day enable row level security;
alter table audit_quota_day force row level security;
create policy audit_quota_day_control on audit_quota_day for all using (true) with check (true);
revoke all on audit_quota_day from public;
