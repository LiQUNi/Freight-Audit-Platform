create table app_user (
 username varchar(80) primary key, password_hash text not null, role varchar(20) not null
);
create table dataset (
 id uuid primary key, name varchar(200) not null, kind varchar(30) not null,
 sha256 varchar(64) not null, body jsonb not null, created_by varchar(80) not null,
 created_at timestamptz not null default now(), unique(kind,sha256)
);
create table audit_run (
 id uuid primary key, dataset_id uuid not null references dataset(id), status varchar(30) not null,
 rule_version varchar(40) not null, as_of_date date not null, completed_count int not null default 0,
 error text, created_at timestamptz not null default now(), finished_at timestamptz,
 statistics jsonb, job_execution_id bigint
);
create table shipment_result (
 run_id uuid not null references audit_run(id), tracking_id varchar(150) not null,
 currency varchar(8) not null, status varchar(50) not null, recoverable numeric(20,2),
 body jsonb not null, primary key(run_id,tracking_id)
);
create table dispute_case (
 id uuid primary key, run_id uuid not null, tracking_id varchar(150) not null,
 status varchar(30) not null default 'PENDING_REVIEW', version bigint not null default 0,
 draft text, updated_at timestamptz not null default now(),
 foreign key(run_id,tracking_id) references shipment_result(run_id,tracking_id), unique(run_id,tracking_id)
);
create table audit_event (
 id bigserial primary key, actor varchar(80) not null, action varchar(50) not null,
 resource_id varchar(160) not null, detail jsonb not null, created_at timestamptz not null default now()
);
create table extraction (
 id uuid primary key, actor varchar(80) not null, filename text not null, sha256 varchar(64) not null,
 raw_bytes bytea not null, raw_text text not null, masked_text text not null,
 body jsonb, status varchar(30) not null, error text, created_at timestamptz not null default now()
);
create index result_status_idx on shipment_result(run_id,status);
create index event_resource_idx on audit_event(resource_id,id);
create index run_dataset_idx on audit_run(dataset_id,created_at);
