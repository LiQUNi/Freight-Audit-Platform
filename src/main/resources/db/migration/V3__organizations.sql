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
alter table audit_run add column initiated_by varchar(80);
create index dataset_space on dataset(space,created_at);
create index run_dataset on audit_run(dataset_id,created_at);
