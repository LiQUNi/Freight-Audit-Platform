-- V3-05-B：准入绑定重试工作清单。
-- claim_binding 使用 FORCE ROW LEVEL SECURITY，运行账号无法跨租户枚举待重试空间；
-- 这里只保存“哪个空间还有待重试绑定”的标识（无金额、无案件内容），由同一事务维护。
create table binding_work(
  space varchar(100) primary key,
  created_at timestamptz not null default now()
);

-- 迁移时把历史待处理绑定登记进来（空库时无行；RLS 下按当前空租户读不到也安全）。
insert into binding_work(space)
select distinct b.space from claim_binding b where b.state in ('PENDING_BIND','RELEASE_PENDING')
on conflict do nothing;

comment on table binding_work is '绑定/释放重试的空间队列：只含空间标识，不复制金额或案件事实；处理后立即删除';
