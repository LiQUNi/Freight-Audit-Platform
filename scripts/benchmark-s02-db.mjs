import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {randomUUID,createHash} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';
import {base,output as isolatedOutput} from './isolated.mjs';
const output=isolatedOutput.replace(/\/browser$/,'/performance');mkdirSync(output,{recursive:true});
assert.equal(process.env.AUDIT_TASK,'S02-B');
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const username='s02_perf_'+randomUUID().slice(0,8),password=randomUUID(),rows=1200;
const report={synthetic:true,mode:'db',base,output,sha256:state.sha256,username,seed:'CN000000..CN001199 / 2026-10-15 / BASE6960 / CNY',
 rows,charges:rows,clientConcurrency:1,workerConcurrency:2,tenantConcurrency:1,hikariMaximumPoolSize:30,modelCalls:0,warmups:[],rounds:[],errors:[],
 percentile:'nearest_rank',units:'milliseconds',clientPollMs:1000,notes:['Each round contains five sequential recalculations; this is a DB dispatch baseline, not a production capacity claim.','1200 rows do not substitute for the original 100000-row workload.','queueMs is PG started_at minus created_at and includes transaction preparation; pure post-commit queue wait is not measured.','executionMs is execution-claim start through committed publication, including validation and checkpoints; client end-to-end includes terminal-state observation delay.','DB transaction counters are not SQL query counts; peak DB CPU and lock wait time are not measured by boundary samples.']};
const save=()=>writeFileSync(output+'/benchmark.json',JSON.stringify(report,null,2));save();
const sql=query=>execFileSync('docker',['exec',state.container,'psql','-q','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-Atc',query],{encoding:'utf8'}).trim();
const resource=()=>({app:JSON.parse(execFileSync('powershell',['-NoProfile','-Command',`$p=Get-Process -Id ${Number(state.pid)};@{cpuSeconds=$p.CPU;workingSetBytes=$p.WorkingSet64;peakWorkingSetBytes=$p.PeakWorkingSet64;threads=$p.Threads.Count}|ConvertTo-Json -Compress`],{encoding:'utf8'})),
 db:JSON.parse(sql(`select json_build_object('utc',clock_timestamp(),'version',current_setting('server_version'),'commits',xact_commit,'rollbacks',xact_rollback,'blocksRead',blks_read,'blocksHit',blks_hit,'tuplesFetched',tup_fetched,'runtimeBackends',(select count(*) from pg_stat_activity where usename='${state.runtimeRole}'),'activeRuntimeBackends',(select count(*) from pg_stat_activity where usename='${state.runtimeRole}' and state='active'),'lockWaitsAtBoundary',(select count(*) from pg_stat_activity where wait_event_type='Lock')) from pg_stat_database where datname=current_database()`))});
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n'+Array.from({length:rows},(_,i)=>`CN${String(i).padStart(6,'0')},2026-10-15,500,10,10,10,否,否`).join('\n')+'\n';
const bills='账单号,行号,运单号,费目,计费克,收费分\n'+Array.from({length:rows},(_,i)=>`OCT1,L${String(i).padStart(6,'0')},CN${String(i).padStart(6,'0')},BASE,500,6960`).join('\n')+'\n';
report.warehouseSha256=createHash('sha256').update(warehouse).digest('hex');report.billsSha256=createHash('sha256').update(bills).digest('hex');
writeFileSync(output+'/warehouse.csv',warehouse);writeFileSync(output+'/bills.csv',bills);
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN'});page.setDefaultTimeout(30000);
 await page.goto(base+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);await page.getByRole('button',{name:'登录',exact:true}).click();await page.locator('nav').waitFor();
 const session=await(await page.request.get(base+'/api/session')).json(),headers={[session.csrfHeader]:session.csrfToken};
 const post=async(path,data,status=200)=>{const response=await page.request.post(base+path,{headers,...(data?{data}:{}),timeout:600000});assert.equal(response.status(),status,path+' '+await response.text());return response.json();};
 const tariff=await post('/api/tariffs',{carrier:'CN',contract:'C-S02-PERF',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'});
 for(const action of ['submit','approve','publish'])await post('/api/tariffs/'+tariff.id+'/'+action);
 async function waitRun(run){
  const deadline=performance.now()+600000;
  while(performance.now()<deadline){
   const response=await page.request.get(base+'/api/relations/runs/'+run);assert.equal(response.status(),200);
   const value=await response.json();
   if(value.status==='COMPLETED')return;
   if(['FAILED','CANCELLED','INTERRUPTED'].includes(value.status))throw Error(value.error||value.status);
   await new Promise(resolve=>setTimeout(resolve,1000));
  }
  throw Error('reconciliation completion timed out');
 }
 const multipart={name:'S02 deterministic DB dispatch baseline',carrier:'CN',contract:'C-S02-PERF',warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bills)}};
 let response=await page.request.post(base+'/api/relations/preview',{headers,multipart,timeout:600000});assert.equal(response.status(),200);const preview=await response.json();
 const importedAt=performance.now();response=await page.request.post(base+'/api/relations/import',{headers,multipart:{...multipart,confirmation:preview.hash},timeout:600000});assert.equal(response.status(),202);const imported=await response.json();
 report.importSubmitMs=performance.now()-importedAt;report.input=imported.id;await waitRun(imported.run);report.importEndToEndMs=performance.now()-importedAt;
 async function sample(){
  const start=performance.now(),accepted=await post('/api/relations/'+report.input+'/recalculate',null,202),submitMs=performance.now()-start;
  assert.equal(accepted.runs.length,1);const run=accepted.runs[0];await waitRun(run);const endToEndMs=performance.now()-start;
  const database=JSON.parse(sql(`select json_build_object('run',r.id,'status',r.status,'offset',r.chunk_offset,'total',r.total_units,'queueMs',extract(epoch from (r.started_at-r.created_at))*1000,'executionMs',extract(epoch from (r.finished_at-r.started_at))*1000,'resultDigest',r.statistics->>'resultDigest','expectedMoney',r.statistics->>'expected_total','dispatchState',(select state from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id order by generation desc limit 1),'assessmentRows',(select count(*) from charge_assessment a where a.space=r.space and a.run_id=r.id),'distinctChargeRows',(select count(distinct charge_revision_id) from charge_assessment a where a.space=r.space and a.run_id=r.id)) from audit_run r where r.id='${run}'`));
  assert.equal(database.status,'COMPLETED');assert.equal(database.offset,rows);assert.equal(database.total,rows);assert.equal(database.assessmentRows,rows);assert.equal(database.distinctChargeRows,rows);assert.equal(database.expectedMoney,'72576.00');
  return {submitMs,endToEndMs,...database};
 }
 report.warmups.push(await sample());save();
 const percentile=(values,p)=>[...values].sort((a,b)=>a-b)[Math.max(0,Math.ceil(values.length*p)-1)];
 for(let round=1;round<=3;round++){
  const item={round,startedUtc:new Date().toISOString(),before:resource(),samples:[]};report.rounds.push(item);save();
  const measured=performance.now();
  for(let i=0;i<5;i++){item.samples.push(await sample());save();}
  item.durationMs=performance.now()-measured;item.after=resource();item.successes=item.samples.length;item.failures=0;item.timeouts=0;
  for(const metric of ['submitMs','queueMs','executionMs','endToEndMs'])item[metric]={p50:percentile(item.samples.map(x=>x[metric]),.5),p95:percentile(item.samples.map(x=>x[metric]),.95),p99:percentile(item.samples.map(x=>x[metric]),.99)};
  item.completedRunsPerSecond=item.samples.length/(item.durationMs/1000);save();
 }
 report.passed=true;
 // Synthetic account secret stays only in ignored work storage for same-input C/D comparison.
 mkdirSync('work/tech-upgrade/S02-B',{recursive:true});writeFileSync('work/tech-upgrade/S02-B/benchmark-account.json',JSON.stringify({username,password,input:report.input,tariff:tariff.id,warehouseSha256:report.warehouseSha256,billsSha256:report.billsSha256}));
 console.log(JSON.stringify({ok:true,output,rounds:report.rounds.map(({round,submitMs,queueMs,executionMs,endToEndMs,completedRunsPerSecond})=>({round,submitMs,queueMs,executionMs,endToEndMs,completedRunsPerSecond}))},null,2));
}catch(error){report.errors.push({time:new Date().toISOString(),message:error.message});throw error;}
finally{await browser.close();save();}
