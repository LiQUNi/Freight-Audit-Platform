alter table dispute_case add column draft_by varchar(80);
alter table dispute_case add column returned_reason varchar(400);
alter table dispute_case add column approved_by varchar(80);
create table carrier_decision (
 case_id uuid primary key references dispute_case(id),
 space varchar(100) not null, reference varchar(100) not null,
 accepted numeric(20,2) not null check(accepted>=0),
 rejected numeric(20,2) not null check(rejected>=0),
 reason varchar(400) not null, actor varchar(80) not null,
 created_at timestamptz not null default now(),unique(space,reference),unique(space,case_id)
);
create table refund_entry (
 id uuid primary key,space varchar(100) not null,case_id uuid not null,
 reference varchar(100) not null,amount numeric(20,2) not null check(amount<>0),
 reversal_of uuid unique references refund_entry(id),actor varchar(80) not null,
 note varchar(400) not null, created_at timestamptz not null default now(),
 foreign key(space,case_id) references carrier_decision(space,case_id),
 unique(space,reference),check((reversal_of is null)=(amount>0))
);
create index refund_case on refund_entry(case_id);
create view recovery_balance as
select c.id,c.tracking_id,c.run_id,c.approved_by,c.updated_at,d.space,s.currency,s.recoverable as requested,
 a.accepted,a.rejected,a.reference,a.reason,coalesce(sum(e.amount),0) as paid,
 a.accepted-coalesce(sum(e.amount),0) as remaining
from dispute_case c join audit_run r on r.id=c.run_id join dataset d on d.id=r.dataset_id
join shipment_result s on (c.run_id,c.tracking_id)=(s.run_id,s.tracking_id)
left join carrier_decision a on a.case_id=c.id and a.space=d.space
left join refund_entry e on e.case_id=c.id and e.space=d.space
where c.status='DISPUTE_SENT'
group by c.id,d.space,s.currency,s.recoverable,a.case_id;
