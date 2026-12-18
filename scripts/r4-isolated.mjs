import {execFileSync} from 'node:child_process';
import {readFileSync,mkdirSync} from 'node:fs';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const task=process.env.AUDIT_TASK;
assert(['S02-A','S02-B','S02-C','S02-D','S03-D','S04'].includes(task)||/^R4-0[0-6]-\d\d$/.test(task),'缺少已支持的隔离验收编号');
assert(![8086,8087].includes(state.port));assert.equal(state.database,'audit_r4_preview');assert.equal(state.model,false);
const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8'}).trim();
const db=JSON.parse(docker('inspect',state.container))[0];
if(['S02-C','S02-D','S03-D','S04'].includes(task)){
 assert.equal(state.reconciliationMode,'rabbit');
 const broker=JSON.parse(docker('inspect','freight-audit-s02-mq-rabbitmq-1'))[0];
 assert.equal(broker.Config.Labels['audit.scope'],'s02-isolated');assert(broker.State.Running);
 assert.equal(broker.NetworkSettings.Ports['5672/tcp'][0].HostIp,'127.0.0.1');
 assert.equal(Number(broker.NetworkSettings.Ports['5672/tcp'][0].HostPort),Number(state.rabbitPort||56796));
}
assert.equal(db.Config.Labels['audit.scope'],'r4-isolated');assert(db.State.Running);
assert.equal(db.NetworkSettings.Ports['5432/tcp'][0].HostIp,'127.0.0.1');
assert.equal(db.NetworkSettings.Ports['5432/tcp'][0].HostPort,String(state.databasePort));
assert.equal(docker('exec',state.container,'psql','-U','freight','-d',state.database,'-Atc','select current_database()'),state.database);
assert(/^[a-z][a-z0-9_]+$/.test(state.runtimeRole));
assert.equal(docker('exec',state.container,'psql','-U','freight','-d',state.database,'-Atc',
 `select r.rolsuper or r.rolbypassrls or exists(select 1 from pg_class where relowner=r.oid) from pg_roles r where rolname='${state.runtimeRole}'`),'f');
const pid=execFileSync('powershell',['-NoProfile','-Command',`(Get-NetTCPConnection -State Listen -LocalPort ${Number(state.port)}).OwningProcess`],{encoding:'utf8'}).trim();
assert.equal(Number(pid),state.pid);
assert.equal(createHash('sha256').update(readFileSync(state.jar)).digest('hex').toUpperCase(),state.sha256);
export const base=`http://127.0.0.1:${state.port}`;
if(process.env.AUDIT_URL)assert.equal(process.env.AUDIT_URL,base);
export const output=['S02-A','S02-B','S02-C','S02-D','S03-D','S04'].includes(task)?`reports/tech-upgrade/${task}/${Date.now()}/browser`:`reports/r4/${task}/${Date.now()}`;
mkdirSync(output,{recursive:true});console.log(output);
