// S04 FINAL-01: isolated fresh DB migration and V34 backup upgrade verification.
// Uses only the r4-isolated PostgreSQL container and synthetic data.
import {execFileSync,spawn} from 'node:child_process';
import {existsSync,mkdirSync,readFileSync,writeFileSync,openSync,closeSync,copyFileSync} from 'node:fs';
import {createHash,randomBytes,randomUUID} from 'node:crypto';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import assert from 'node:assert/strict';

const CONTAINER='audit-r4-preview-pg';
const DB_PORT=55441;
const FINAL_JAR='target/freight-audit-platform-1.0.0.jar';
const V34_JAR='work/tech-upgrade/S02-A/baseline-S01.jar';
const V34_JAR_SHA='E948448945248D4319E111BAF71FC780563DBB330B08E048D6251392E9EBFB4B';
const OUT=process.env.S04_OUT||'reports/tech-upgrade/S04/20261218124837';
const DB_DIR=OUT+'/db';
const WORK='work/s04';
mkdirSync(DB_DIR,{recursive:true});mkdirSync(WORK,{recursive:true});

const sh=(cmd,args,opts={})=>execFileSync(cmd,args,{encoding:'utf8',maxBuffer:64*1024*1024,...opts});
const docker=(...args)=>sh('docker',args).trim();
const sha256=path=>createHash('sha256').update(readFileSync(path)).digest('hex').toUpperCase();
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const report={started:new Date().toISOString(),out:OUT,container:CONTAINER,checks:{},fresh:{},upgrade:{}};
const save=()=>writeFileSync(DB_DIR+'/migration-verification.json',JSON.stringify(report,null,2));
save();

function ensureContainer(){
 const info=JSON.parse(docker('inspect',CONTAINER))[0];
 assert.equal(info.Config.Labels['audit.scope'],'r4-isolated');
 assert.equal(info.State.Running,true);
 assert.equal(info.NetworkSettings.Ports['5432/tcp'][0].HostIp,'127.0.0.1');
 assert.equal(Number(info.NetworkSettings.Ports['5432/tcp'][0].HostPort),DB_PORT);
 const ownerPassword=(info.Config.Env.find(v=>v.startsWith('POSTGRES_PASSWORD='))||'').slice(18);
 assert.ok(ownerPassword.length>=16);
 return {ownerPassword};
}
function psql(db,sql,{role='freight',allowFail=false}={}){
 const args=['exec',CONTAINER,'psql','-q','-U',role,'-d',db,'-v','ON_ERROR_STOP=1','-Atc',sql];
 try{return sh('docker',args).trim();}catch(error){
  if(allowFail)return {failed:true,stderr:String(error.stderr||''),stdout:String(error.stdout||''),message:error.message};
  throw error;
 }
}
function psqlJson(db,sql,opts={}){return JSON.parse(psql(db,sql,opts));}
function resetDb(db){
 psql('postgres',`select pg_terminate_backend(pid) from pg_stat_activity where datname='${db}' and pid<>pg_backend_pid()`);
 psql('postgres',`drop database if exists "${db}"`);
 psql('postgres',`create database "${db}" owner freight`);
}
function dropRoleIfExists(role){
 const exists=psql('postgres',`select count(*) from pg_roles where rolname='${role}'`)==='1';
 if(exists){
  psql('postgres',`select pg_terminate_backend(pid) from pg_stat_activity where usename='${role}' and pid<>pg_backend_pid()`);
  psql('postgres',`drop role if exists "${role}"`);
 }
}
function bootstrap(jar,db,runtimeRole,runtimePassword,ownerPassword,logPath,secrets){
 const props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${db}?reWriteBatchedInserts=true`,
  'spring.datasource.username':'freight','spring.datasource.password':ownerPassword,
  'spring.flyway.enabled':true,'spring.batch.jdbc.initialize-schema':'always',
  'audit.bootstrap-only':true,'audit.runtime-role':runtimeRole,'audit.runtime-password':runtimePassword,
  'audit.reconciliation.mode':'db','audit.admin-password':secrets.admin,'audit.reviewer-password':secrets.reviewer,
  'audit.viewer-password':secrets.viewer,'audit.model-key':'','audit.schedule.enabled':false,
  'audit.recover-on-startup':false,'server.port':0,'management.tracing.export.otlp.enabled':false
 };
 const fd=openSync(logPath,'w');
 sh('java',['-Xmx2g','-jar',jar],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],timeout:180000,windowsHide:true});
 closeSync(fd);
}
function tableColumns(db){
 const rows=psqlJson(db,`select coalesce(json_agg(json_build_object('table',table_name,'column',column_name) order by table_name,ordinal_position),'[]') from information_schema.columns where table_schema='public'`);
 const map={};
 for(const row of rows){(map[row.table]||=[]).push(row.column);}
 return map;
}
function historySummary(db,fixedColumns){
 const cols=fixedColumns||tableColumns(db);
 const result={};
 for(const [table,columns] of Object.entries(cols)){
  if(table==='flyway_schema_history')continue;
  const list=columns.map(c=>`"${c}"`).join(',');
  const row=psql(db,`select count(*)::text||'|'||coalesce(md5(string_agg(row_digest,'' order by row_digest)),'') from (select md5(row(${list})::text) row_digest from "${table}") s`);
  const [count,digest]=row.split('|');
  result[table]={count:Number(count),digest};
 }
 return result;
}
function compareSummaries(before,after,label){
 const diffs=[];
 for(const [table,value] of Object.entries(before)){
  const other=after[table];
  if(!other){diffs.push(`${table}:missing`);continue;}
  if(value.count!==other.count||value.digest!==other.digest)diffs.push(`${table}:${JSON.stringify(value)}->${JSON.stringify(other)}`);
 }
 assert.deepEqual(diffs,[],`${label} 历史数据摘要变化: ${diffs.join('; ')}`);
 return {tables:Object.keys(before).length,diffs:0};
}
function schemaChecks(db){
 const version=Number(psql(db,'select max(version::int) from flyway_schema_history'));
 const failed=Number(psql(db,'select count(*) from flyway_schema_history where not success'));
 const migrations=Number(psql(db,'select count(*) from flyway_schema_history'));
 const tenantTables=psqlJson(db,`select coalesce(json_agg(t.table_name order by t.table_name),'[]') from information_schema.columns c join information_schema.tables t on t.table_schema=c.table_schema and t.table_name=c.table_name where c.table_schema='public' and c.column_name='space' and t.table_type='BASE TABLE'`);
 const rlsMissing=psqlJson(db,`select coalesce(json_agg(c.relname order by c.relname),'[]') from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind='r' and exists(select 1 from information_schema.columns ic where ic.table_schema='public' and ic.table_name=c.relname and ic.column_name='space') and not c.relrowsecurity`);
 const forceMissing=psqlJson(db,`select coalesce(json_agg(c.relname order by c.relname),'[]') from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind='r' and exists(select 1 from information_schema.columns ic where ic.table_schema='public' and ic.table_name=c.relname and ic.column_name='space') and c.relrowsecurity and not c.relforcerowsecurity`);
 const expectedNoRls=['audit_run_directory','audit_schedule_directory','document_task_directory'];
 const expectedNonForce=['app_user','audit_alert','invitation','membership','organization'];
 const unexpectedNoRls=rlsMissing.filter(v=>!expectedNoRls.includes(v));
 const unexpectedNonForce=forceMissing.filter(v=>!expectedNonForce.includes(v));
 const globalControlRls=psqlJson(db,`select json_build_object('rls',relrowsecurity,'force',relforcerowsecurity) from pg_class where relname='audit_quota_day'`);
 const policies=Number(psql(db,"select count(*) from pg_policies where schemaname='public'"));
 const compositeFks=psqlJson(db,`select coalesce(json_agg(conname order by conname),'[]') from pg_constraint c join pg_class t on t.oid=c.conrelid join pg_namespace n on n.oid=t.relnamespace where n.nspname='public' and c.contype='f' and array_length(c.conkey,1)>1`);
 const requiredTables=['reconciliation_dispatch','reconciliation_dispatch_capacity','reconciliation_outbox','reconciliation_resource_lock','audit_quota_day'];
 const present=psqlJson(db,`select coalesce(json_agg(table_name order by table_name),'[]') from information_schema.tables where table_schema='public' and table_name = any(array[${requiredTables.map(v=>`'${v}'`).join(',')}])`);
 const missingTables=requiredTables.filter(v=>!present.includes(v));
 const runtimeRole=db.endsWith('fresh')?'audit_s04_fresh_rt':db.endsWith('restore')?'audit_s04_v34_up_rt':null;
 let role=null;
 if(runtimeRole){
  const row=psqlJson(db,`select json_build_object('super',rolsuper,'bypassrls',rolbypassrls,'createdb',rolcreatedb,'createrole',rolcreaterole,'owns', (select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relowner=pg_roles.oid)) from pg_roles where rolname='${runtimeRole}'`);
  role=row;
  assert.equal(row.super,false);assert.equal(row.bypassrls,false);assert.equal(row.createdb,false);assert.equal(row.createrole,false);assert.equal(row.owns,0);
 }
 assert.deepEqual(unexpectedNoRls,[],'非预期无 RLS 表');
 assert.deepEqual(unexpectedNonForce,[],'非预期未强制 RLS 表');
 assert.equal(globalControlRls.rls,true);assert.equal(globalControlRls.force,true);
 return {version,failed,migrations,tenantTables:tenantTables.length,rlsMissing,forceMissing,unexpectedNoRls,unexpectedNonForce,globalControlRls,policies,compositeFks:compositeFks.length,requiredTablesPresent:present,missingTables,role};
}

const owner=ensureContainer();
const secrets={admin:randomBytes(24).toString('hex'),reviewer:randomBytes(24).toString('hex'),viewer:randomBytes(24).toString('hex')};
const freshRuntime=randomBytes(24).toString('hex');
const v34SourceRuntime=randomBytes(24).toString('hex');
const v34UpgradeRuntime=randomBytes(24).toString('hex');
writeFileSync(WORK+'/migration-secrets.json',JSON.stringify({freshRuntime,v34SourceRuntime,v34UpgradeRuntime,secrets},null,2));

let v34App=null;
let browser=null;
try{
 // ---------- FINAL-01 fresh DB ----------
 const fresh='audit_s04_fresh';
 resetDb(fresh);resetDb('audit_s04_v34_src');resetDb('audit_s04_v34_restore');
 dropRoleIfExists('audit_s04_fresh_rt');dropRoleIfExists('audit_s04_v34_src_rt');dropRoleIfExists('audit_s04_v34_up_rt');
 bootstrap(FINAL_JAR,fresh,'audit_s04_fresh_rt',freshRuntime,owner.ownerPassword,WORK+'/fresh-bootstrap.log',secrets);
 const freshSchema=schemaChecks(fresh);
 assert.equal(freshSchema.version,49);assert.equal(freshSchema.failed,0);assert.equal(freshSchema.migrations,49);
 assert.deepEqual(freshSchema.missingTables,[]);
 assert.ok(freshSchema.tenantTables>20);assert.ok(freshSchema.policies>20);assert.ok(freshSchema.compositeFks>20);
 // Direct runtime role RLS and DDL denial on isolated fresh DB.
 psql(fresh,`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(gen_random_uuid(),'user:s04_rls_a','CN','C-S04-RLS',date '2026-10-01',date '2026-10-31',5000,'{}'::jsonb,'s04','PUBLISHED',now(),'s04')`);
 const crossTenant=psql(fresh,`begin; set local audit.tenant='user:s04_rls_b'; select count(*) from tariff_version where space='user:s04_rls_a'; commit;`,{role:'audit_s04_fresh_rt'}).split(/\r?\n/).find(v=>/^\d+$/.test(v));
 const sameTenant=psql(fresh,`begin; set local audit.tenant='user:s04_rls_a'; select count(*) from tariff_version where space='user:s04_rls_a'; commit;`,{role:'audit_s04_fresh_rt'}).split(/\r?\n/).find(v=>/^\d+$/.test(v));
 assert.equal(Number(crossTenant),0,'runtime 角色跨租户查询必须为 0');
 assert.equal(Number(sameTenant),1,'runtime 角色同租户查询应为 1');
 const ddlDenied=psql(fresh,'create table public.s04_runtime_ddl_denied(x int)',{role:'audit_s04_fresh_rt',allowFail:true});
 assert.equal(ddlDenied.failed,true,'runtime 角色不得执行 DDL');
 const seededUsers=Number(psql(fresh,"select count(*) from app_user where username in ('admin','reviewer','viewer')"));
 assert.equal(seededUsers,3,'fresh DB 仅应有 bootstrap 合成账号，无空壳业务数据');
 const freshTableNames=psqlJson(fresh,`select coalesce(json_agg(table_name order by table_name),'[]') from information_schema.tables where table_schema='public' and table_type='BASE TABLE'`);
 const freshTables=freshTableNames.map(table=>({table,count:Number(psql(fresh,`select count(*) from "${table}"`))}));
 report.fresh={schema:freshSchema,rls:{crossTenant:Number(crossTenant),sameTenant:Number(sameTenant)},ddlDenied:ddlDenied.failed,seededUsers,nonEmptyTables:freshTables.filter(v=>v.count>0).map(v=>v.table)};
 report.checks.freshMigration49=true;report.checks.freshRlsAndRole=true;save();

 // ---------- V34 synthetic source ----------
 assert.ok(existsSync(V34_JAR));assert.equal(sha256(V34_JAR),V34_JAR_SHA);
 const src='audit_s04_v34_src';
 bootstrap(V34_JAR,src,'audit_s04_v34_src_rt',v34SourceRuntime,owner.ownerPassword,WORK+'/v34-bootstrap.log',secrets);
 assert.equal(Number(psql(src,'select max(version::int) from flyway_schema_history')),34);
 // Start V34 app as runtime role and create ordinary-account synthetic facts.
 const v34Log=WORK+'/v34-app.log';const fd=openSync(v34Log,'w');
 const v34Props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${src}?reWriteBatchedInserts=true`,
  'spring.datasource.username':'audit_s04_v34_src_rt','spring.datasource.password':v34SourceRuntime,
  'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
  'audit.model-key':'','audit.admin-password':'','audit.runtime-password':'',
  'audit.schedule.enabled':false,'audit.recover-on-startup':false,
  'server.port':8095,'server.address':'127.0.0.1','management.tracing.export.otlp.enabled':false
 };
 v34App=spawn('java',['-Xmx2g','-jar',V34_JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(v34Props)},stdio:['ignore',fd,fd],windowsHide:true});
 closeSync(fd);
 const BASE='http://127.0.0.1:8095';
 for(let i=0;i<120;i++){
  if(v34App.exitCode!==null)throw Error('V34 基线应用提前退出，日志 '+v34Log);
  try{const r=await fetch(BASE+'/health');if(r.status===200)break;}catch{}
  await sleep(500);
  if(i===119)throw Error('V34 基线应用健康检查超时');
 }
 browser=await chromium.launch();
 const context=await browser.newContext({locale:'zh-CN'});
 const page=await context.newPage();page.setDefaultTimeout(30000);
 const username='s04_v34_'+randomUUID().slice(0,8),password=randomUUID();
 await page.goto(BASE+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.goto(BASE+'/login');await page.locator('[name=username]').fill(username);await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();await page.waitForURL(url=>!url.pathname.startsWith('/login'));await page.locator('nav').waitFor();
 const csrf=async()=>{const v=await(await page.request.get(BASE+'/api/session')).json();return {[v.csrfHeader]:v.csrfToken};};
 const contract='C-S04-V34';
 const terms={carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
 let response=await page.request.post(BASE+'/api/tariffs',{headers:await csrf(),data:terms});assert.equal(response.status(),200,await response.text());
 const tariff=await response.json();
 for(const action of ['submit','approve','publish']){response=await page.request.post(BASE+'/api/tariffs/'+tariff.id+'/'+action,{headers:await csrf()});assert.equal(response.status(),200,action+' '+await response.text());}
 const rows=5;const wh=['运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消'];const bl=['账单号,行号,运单号,费目,计费克,收费分'];
 for(let i=1;i<=rows;i++){wh.push(`V34${i},2026-10-15,500,10,10,10,否,否`);bl.push(`V34BILL,L${i},V34${i},BASE,500,6960`);}
 const multipart={name:'S04 V34 synthetic',carrier:'CN',contract,warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(wh.join('\n')+'\n')},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bl.join('\n')+'\n')}};
 response=await page.request.post(BASE+'/api/relations/preview',{headers:await csrf(),multipart,timeout:600000});assert.equal(response.status(),200,await response.text());
 const preview=await response.json();
 response=await page.request.post(BASE+'/api/relations/import',{headers:await csrf(),multipart:{...multipart,confirmation:preview.hash},timeout:600000});assert.equal(response.status(),200,'V34 同步导入应返回 200: '+await response.text());
 const imported=await response.json();
 response=await page.request.get(BASE+'/api/relations/'+imported.id+'?offset=0&limit=1');assert.equal(response.status(),200,await response.text());
 const detail=await response.json();assert.equal(detail.published,true);
 const assessment=psql(src,`select id from charge_assessment where space='user:${username}' and difference>0 and eligibility='ELIGIBLE' order by difference desc limit 1`);
 if(assessment){response=await page.request.post(BASE+'/api/cases?assessment='+assessment+'&title=S04%E5%90%88%E6%88%90%E5%8E%86%E5%8F%B2%E6%A1%88%E4%BB%B6&reason=V34%E5%A4%87%E4%BB%BD%E5%8D%87%E7%BA%A7',{headers:await csrf()});assert.equal(response.status(),200,await response.text());}
 await browser.close();browser=null;
 v34App.kill('SIGKILL');await sleep(500);
 const sourceCounts=psqlJson(src,`select json_build_object('users',(select count(*) from app_user),'tariffs',(select count(*) from tariff_version),'inputs',(select count(*) from parcel_input_revision),'runs',(select count(*) from audit_run),'assessments',(select count(*) from charge_assessment),'cases',(select count(*) from dispute_case))`);
 assert.ok(sourceCounts.users>=4&&sourceCounts.tariffs>=1&&sourceCounts.inputs>=1&&sourceCounts.runs>=1&&sourceCounts.assessments>=5);
 const sourceColumns=tableColumns(src);
 const sourceSummary=historySummary(src,sourceColumns);
 // ---------- Backup, restore and upgrade ----------
 const dumpPath=DB_DIR+'/v34-synthetic.dump';
 docker('exec',CONTAINER,'pg_dump','-U','freight','-Fc','-d',src,'-f','/tmp/s04-v34.dump');
 docker('cp',`${CONTAINER}:/tmp/s04-v34.dump`,dumpPath);
 const dumpSha=sha256(dumpPath);
 const restore='audit_s04_v34_restore';
 resetDb(restore);
 docker('cp',dumpPath,`${CONTAINER}:/tmp/s04-v34-restore.dump`);
 docker('exec',CONTAINER,'pg_restore','-U','freight','-d',restore,'--exit-on-error','/tmp/s04-v34-restore.dump');
 assert.equal(Number(psql(restore,'select max(version::int) from flyway_schema_history')),34);
 const restoredSummary=historySummary(restore,sourceColumns);
 const restoreCheck=compareSummaries(sourceSummary,restoredSummary,'V34 备份恢复');
 bootstrap(FINAL_JAR,restore,'audit_s04_v34_up_rt',v34UpgradeRuntime,owner.ownerPassword,WORK+'/v34-upgrade.log',secrets);
 const upgradedSchema=schemaChecks(restore);
 assert.equal(upgradedSchema.version,49);assert.equal(upgradedSchema.failed,0);assert.equal(upgradedSchema.migrations,49);
 assert.deepEqual(upgradedSchema.missingTables,[]);
 const upgradedSummary=historySummary(restore,sourceColumns);
 const upgradeCheck=compareSummaries(sourceSummary,upgradedSummary,'V34 升级到 V49');
 const newTables=['reconciliation_dispatch','reconciliation_dispatch_capacity','reconciliation_outbox','reconciliation_resource_lock','audit_quota_day'];
 const newTableCounts=Object.fromEntries(newTables.map(t=>[t,Number(psql(restore,`select count(*) from "${t}"`))]));
 assert.ok(Object.values(newTableCounts).every(v=>v===0),'升级新增表不得出现空壳/伪造数据');
 const newColumns=psqlJson(restore,`select coalesce(json_agg(column_name order by column_name),'[]') from information_schema.columns where table_schema='public' and table_name='audit_run' and column_name in ('input_manifest','request_actor','request_organization_role','request_kind')`);
 assert.deepEqual(newColumns,['input_manifest','request_actor','request_kind','request_organization_role']);
 report.upgrade={sourceCounts,sourceTables:Object.keys(sourceSummary).length,dump:{path:dumpPath,sha256:dumpSha},restoreCheck,upgradeCheck,upgradedSchema,newTableCounts,newColumns};
 report.checks.v34BackupUpgrade=true;report.checks.v34HistoryUnchanged=true;report.checks.v34SchemaRlsFkRole=true;save();

 report.finished=new Date().toISOString();report.passed=true;save();
 console.log(JSON.stringify({passed:true,out:OUT,checks:report.checks,fresh:report.fresh.schema,upgrade:{dump:report.upgrade.dump,sourceTables:report.upgrade.sourceTables,newTableCounts,version:report.upgrade.upgradedSchema.version}},null,2));
}catch(error){
 report.passed=false;report.error=error.stack||String(error);save();console.error('S04 MIGRATION VERIFY FAILED:',error.stack||error);process.exitCode=1;
}finally{
 try{if(browser)await browser.close();}catch{}
 try{if(v34App&&v34App.exitCode===null){v34App.kill('SIGKILL');}}catch{}
}
