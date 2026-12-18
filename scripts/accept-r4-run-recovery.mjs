import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';

// D09 browser acceptance: chunked batches survive a process restart, resume from the
// durable checkpoint, publish atomically and can be cancelled without faking a state.
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d09_'+suffix,password=randomUUID();
const errors=[],report={base,output,synthetic:true,username,steps:[],errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
const sql=text=>execFileSync('docker',['exec',state.container,'psql','-q','-U','freight','-d',state.database,
 '-v','ON_ERROR_STOP=1','-Atc',text],{encoding:'utf8'}).trim();
const rows=1200;
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n'
 +Array.from({length:rows},(_,index)=>`CN${String(index).padStart(6,'0')},2026-10-15,500,10,10,10,否,否`).join('\n')+'\n';
const bills='账单号,行号,运单号,费目,计费克,收费分\n'
 +Array.from({length:rows},(_,index)=>`OCT1,L${String(index).padStart(6,'0')},CN${String(index).padStart(6,'0')},BASE,500,6960`).join('\n')+'\n';
writeFileSync(output+'/warehouse.csv',warehouse);writeFileSync(output+'/bills.csv',bills);
const terms={carrier:'CN',contract:'C-D09',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
 from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
 firstCents:5600,stepCents:400,remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',
 remoteFeeCents:1200,peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
const space='user:'+username;
sql(`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
 values(gen_random_uuid(),'${space}','CN','C-D09',date '2026-10-01',date '2026-10-31',5000,
 '${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`);
async function login(page){
 await page.goto(base+'/login');
 await page.locator('[name=username]').fill(username);
 await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.waitForURL(url=>!url.pathname.startsWith('/login'));
 await page.locator('nav').waitFor();
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(30000);
 page.on('pageerror',error=>errors.push('pageerror: '+error.message));
 await page.goto(base+'/login');
 await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))
  await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();
 await page.getByText('注册成功，请输入密码登录。').waitFor();
 await login(page);
 report.steps.push('register+login');
 await page.goto(base+'/relations');
 await page.locator('#relation-form').waitFor();
 await page.locator('#relation-form [name=name]').fill('D09 分块批次');
 await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
 await page.setInputFiles('#relation-form input[name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bills)});
 await page.locator('#relation-submit').click();
 await page.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'),null,{timeout:120000});
 await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/,{timeout:300000});
 await waitForPublishedInput(page);
 await page.waitForFunction(()=>document.body.textContent.includes('合同应收合计'),null,{timeout:300000});
 const input=new URL(page.url()).searchParams.get('input');
 const detail=await page.locator('#relation-detail').innerText();
 assert.match(detail,/批次 已完成/,'completed batch');
 assert.match(detail,/检查点 1200 \/ 1200 票/,'checkpoint at 1200');
 assert.match(detail,/72576.00/,'expected total');
 assert.match(detail,/结果已原子发布/,'published atomically');
 const published=sql(`select published_run_id from parcel_input_revision where id='${input}'`);
 assert.match(published,/^[0-9a-f-]{36}$/);
 report.input=input;report.publishedRun=published;
 report.steps.push('import 1200 rows in 500-row chunks');
 await page.screenshot({path:output+'/run-completed-1366.png',fullPage:true});
 // Simulate an executor killed mid-batch: a RUNNING run with a dead owner and an old lease.
 const dead=sql(`insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,chunk_offset,fencing_token,lease_owner,lease_expires_at,
  input_manifest,request_actor,request_organization_role,request_kind)
  select gen_random_uuid(),dataset_id,'RUNNING',rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,0,1,'dead-worker',now()-interval '1 minute',
  input_manifest,request_actor,request_organization_role,request_kind
  from audit_run where id='${published}' and space='${space}' returning id`);
 report.interruptedRun=dead;
 // A real restart runs the startup recovery and must locate the batch as interrupted.
 execFileSync('pwsh',['-NoProfile','-Command',`Stop-Process -Id ${Number(state.pid)} -Force`]);
 execFileSync('pwsh',['-NoProfile','-File','scripts/Start-R4Preview.ps1','-Reuse','-ReconciliationMode',state.reconciliationMode||'db','-RabbitPort',String(state.rabbitPort||56796)],{stdio:'ignore'});
 const restarted=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
 assert.notEqual(restarted.pid,state.pid,'preview restarted');
 assert.equal(sql(`select status from audit_run where id='${dead}'`),'INTERRUPTED');
 report.steps.push('restart recovered the running batch as INTERRUPTED');
 await login(page);
 await page.goto(base+'/relations?input='+input);
 await page.waitForFunction(()=>document.body.textContent.includes('合同应收合计'),null,{timeout:60000});
 let panel=await page.locator('#relation-detail').innerText();
 assert.match(panel,/批次 已中断/,'interrupted state is visible');
 assert.match(panel,/进程中断/,'diagnostic preserved');
 assert.match(panel,/72576.00/,'the previous published result stays visible');
 await page.screenshot({path:output+'/run-interrupted-1366.png',fullPage:true});
 const resumed=page.waitForResponse(response=>response.url().includes('/resume'));
 await page.locator('#relation-resume').click();
 assert.equal((await resumed).status(),202);
 await page.waitForFunction(()=>document.body.textContent.includes('批次 已完成'),null,{timeout:300000});
 panel=await page.locator('#relation-detail').innerText();
 assert.match(panel,/检查点 1200 \/ 1200 票/,'resumed to the end');
 assert.equal(sql(`select count(*) from charge_assessment where run_id='${dead}' and space='${space}'`),String(rows));
 assert.equal(sql(`select count(distinct charge_revision_id) from charge_assessment where run_id='${dead}' and space='${space}'`),String(rows));
 assert.equal(sql(`select published_run_id from parcel_input_revision where id='${input}'`),dead);
 report.steps.push('resume from checkpoint and republish');
 await page.setViewportSize({width:390,height:844});
 await page.reload();
 await page.waitForFunction(()=>document.body.textContent.includes('合同应收合计'));
 const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow<=1,'390 overflow '+overflow);
 report.overflow390=overflow;
 await page.screenshot({path:output+'/run-completed-390.png',fullPage:true});
 // Cancel path: an interrupted batch is cancelled by the page without touching the published result.
 const cancelled=sql(`insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,chunk_offset,fencing_token,error,lease_owner,lease_expires_at,
  input_manifest,request_actor,request_organization_role,request_kind)
  select gen_random_uuid(),dataset_id,'INTERRUPTED',rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,500,1,'进程中断',null,null,
  input_manifest,request_actor,request_organization_role,request_kind
  from audit_run where id='${dead}' and space='${space}' returning id`);
 await page.setViewportSize({width:1366,height:900});
 await page.goto(base+'/relations?input='+input);
 await page.waitForFunction(()=>document.body.textContent.includes('继续复算'));
 const cancelResponse=page.waitForResponse(response=>response.url().includes('/cancel'));
 await page.locator('#relation-cancel').click();
 assert.equal((await cancelResponse).status(),200);
 await page.waitForFunction(()=>document.body.textContent.includes('批次 已取消'),null,{timeout:60000});
 assert.equal(sql(`select status from audit_run where id='${cancelled}'`),'CANCELLED');
 assert.equal(sql(`select published_run_id from parcel_input_revision where id='${input}'`),dead,
  'cancelling an unfinished batch never republishes');
 assert.equal(sql(`select coalesce(error,'') from audit_run where id='${cancelled}'`),'用户取消，未发布任何结果');
 report.steps.push('cancel unfinished batch keeps the published result');
 await page.screenshot({path:output+'/run-cancelled-1366.png',fullPage:true});
}finally{
 await browser.close();
}
report.sha256=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,'')).sha256;
report.commit=execFileSync('git',['rev-parse','--short','HEAD'],{encoding:'utf8'}).trim();
save();
console.log(JSON.stringify({ok:true,output,steps:report.steps},null,2));
