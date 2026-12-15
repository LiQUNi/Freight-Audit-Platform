-- D09: chunked, leased and resumable reconciliation runs.
-- A run records the fixed input/contract/implementation digest, advances a durable
-- checkpoint per committed chunk, and only publishes results when it completes.
alter table audit_run add column input_digest char(64)
 check(input_digest is null or input_digest ~ '^[0-9a-f]{64}$');
alter table audit_run add column implementation_id varchar(80);
alter table audit_run add column chunk_offset int not null default 0 check(chunk_offset>=0);
alter table audit_run add column total_units int not null default 0 check(total_units>=0);
alter table audit_run add column fencing_token bigint not null default 0 check(fencing_token>=0);
alter table audit_run add column lease_owner varchar(120);
alter table audit_run add column lease_expires_at timestamptz;
alter table audit_run add column cancel_requested boolean not null default false;
alter table audit_run add column cancelled_at timestamptz;
alter table audit_run add column started_at timestamptz;

-- At most one unfinished run per input; a second executor must join or wait instead
-- of writing a parallel result set for the same confirmed input.
create unique index audit_run_active_input on audit_run(space,input_revision_id)
 where input_revision_id is not null and status in ('QUEUED','RUNNING');

-- The input points at the run whose results are visible to pages and cases.
alter table parcel_input_revision add column published_run_id uuid;
alter table parcel_input_revision add foreign key(space,published_run_id) references audit_run(space,id);
-- Earlier published inputs keep their latest completed run as the visible result set.
update parcel_input_revision i set published_run_id=(
  select r.id from audit_run r where r.space=i.space and r.input_revision_id=i.id and r.status='COMPLETED'
  order by r.created_at desc,r.id desc limit 1)
where i.status='PUBLISHED' and i.published_run_id is null;

-- A completed relation run never changes again; a cancelled one cannot be revived.
-- Legacy dataset runs keep their historical lifecycle without this guard.
create function audit_run_terminal_guard() returns trigger language plpgsql as $$
begin
 if old.input_revision_id is null then return new; end if;
 if old.status in ('COMPLETED','CANCELLED') and new.status is distinct from old.status then
  raise check_violation using message='已结束的复算批次不可重新执行';
 end if;
 if old.status='COMPLETED' and (new.chunk_offset is distinct from old.chunk_offset
  or new.fencing_token is distinct from old.fencing_token) then
  raise check_violation using message='已完成的复算批次检查点不可改写';
 end if;
 return new;
end $$;
create trigger audit_run_terminal_guard before update on audit_run
 for each row execute function audit_run_terminal_guard();
