-- D10: persistent business alerts behind the Chinese inbox and the Prometheus rules.
-- An open alert is unique per business object and code; a resolved one starts a new row
-- when the same failure happens again.
create table audit_alert(
 id uuid primary key default gen_random_uuid(),
 space varchar(64) not null,
 business_type varchar(40) not null,
 business_id varchar(80) not null,
 code varchar(80) not null,
 severity varchar(16) not null check(severity in ('INFO','WARNING','CRITICAL')),
 message text not null,
 state varchar(16) not null default 'OPEN' check(state in ('OPEN','ACKNOWLEDGED','RESOLVED')),
 occurrences int not null default 1 check(occurrences>0),
 detail jsonb not null default '{}'::jsonb,
 first_seen_at timestamptz not null default now(),
 last_seen_at timestamptz not null default now(),
 acknowledged_by varchar(120),
 acknowledged_at timestamptz,
 resolved_by varchar(120),
 resolved_at timestamptz
);
create unique index audit_alert_open_once on audit_alert(space,business_type,business_id,code)
 where state<>'RESOLVED';
create index audit_alert_recent on audit_alert(space,last_seen_at desc);
create index audit_alert_business on audit_alert(space,business_id);
alter table audit_alert enable row level security;
create policy audit_alert_tenant on audit_alert
 using(space=current_setting('audit.tenant',true)) with check(space=current_setting('audit.tenant',true));

-- Trace lookups resolve one business id to its recorded events.
create index audit_event_resource on audit_event(space,resource_id,created_at desc);
