import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {randomUUID,createHash} from 'node:crypto';
import assert from 'node:assert/strict';

const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
assert(![8086,8087].includes(state.port));
assert.equal(state.database,'audit_r4_preview');
assert.equal(state.model,false);
const db=JSON.parse(execFileSync('docker',['inspect',state.container],{encoding:'utf8'}))[0];
assert.equal(db.Config.Labels['audit.scope'],'r4-isolated');
assert(db.State.Running);
assert.equal(db.NetworkSettings.Ports['5432/tcp'][0].HostIp,'127.0.0.1');
assert.equal(db.NetworkSettings.Ports['5432/tcp'][0].HostPort,String(state.databasePort));
assert.equal(execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-Atc','select current_database()'],{encoding:'utf8'}).trim(),state.database);
const listening=execFileSync('powershell',['-NoProfile','-Command',`(Get-NetTCPConnection -State Listen -LocalPort ${Number(state.port)}).OwningProcess`],{encoding:'utf8'}).trim();
assert.equal(Number(listening),state.pid);
assert.equal(createHash('sha256').update(readFileSync(state.jar)).digest('hex').toUpperCase(),state.sha256);
const base=`http://127.0.0.1:${state.port}`;
const output=`reports/r4/R4-01-browser/${Date.now()}`;mkdirSync(output,{recursive:true});
const report={base,jarSha256:state.sha256,synthetic:true,modelCalls:0,checks:[],errors:[]};
const browser=await chromium.launch();
const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:768}});
page.on('pageerror',e=>report.errors.push(e.message));
async function csrf(){let s=await (await page.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken}}
async function register(){
 const username='r4_'+randomUUID().slice(0,8),password=randomUUID();
 await page.goto(base+'/register');
 for(const [key,val] of Object.entries({username,password,confirmPassword:password}))await page.locator(`[name=${key}]`).fill(val);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.waitForURL(/login/);
 await page.locator('[name=username]').fill(username);await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();await page.waitForURL(base+'/');
 return username;
}
async function imported(warehouse,bills){
 const csv=(name,buffer)=>({name,mimeType:'text/csv',buffer:Buffer.from(buffer)});
 const multipart={name:'R4 synthetic '+randomUUID(),carrier:'R4TEST',contract:'R4TEST',divisor:'5000',
 rates:csv('rates.csv','费率编号,起始日期,截止日期,首重分,续重分,偏远费分\nR1,2026-01-01,2026-12-31,1000,1000,1200\n'),
 warehouse:csv('warehouse.csv','运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n'+warehouse),
 bills:csv('bills.csv','账单号,行号,运单号,费目,计费克,收费分\n'+bills)};
 let response=await page.request.post(base+'/parcel/import',{headers:await csrf(),multipart});
 assert.equal(response.status(),200,await response.text());const preview=await response.json();
 assert(preview.preview.includes('0 条待匹配'));
 response=await page.request.post(base+'/parcel/import',{headers:await csrf(),multipart:{...multipart,confirmation:preview.hash}});
 assert.equal(response.status(),200,await response.text());return (await response.json()).id;
}
async function run(data){
 const response=await page.request.post(base+'/runs',{headers:await csrf(),form:{datasetId:data},maxRedirects:0});
 assert.equal(response.status(),302);const id=new URL(response.headers().location,base).searchParams.get('run');
 for(let i=0;i<120;i++){
  const response=await page.request.get(base+`/api/queue/${id}/page`);
  if(response.ok())return {id,rows:(await response.json()).rows};
  assert.equal(response.status(),503);await new Promise(resolve=>setTimeout(resolve,250));
 }
 throw Error('Batch timeout');
}
try{
 report.owner=await register();
 const remote=await run(await imported(' cn001 ,2026-10-01,500,1,1,1,是,否\n','A,L1,CN001,BASE,500,1000\nA,L2,CN001,REMOTE,500,5000\n'));
 const r=remote.rows[0];assert.equal(remote.rows.length,1);assert.equal(r.trackingId,'CN001');
 assert.equal(r.expected,22);assert.equal(r.billed,60);assert.equal(r.recoverable,38);assert.equal(r.eligible,true);
 report.checks.push('CSV规范化关联、22应计费/60账单/38可争议');report.remoteRun=remote.id;
 await page.goto(base+`/results?run=${remote.id}`);await page.getByRole('link',{name:'CN001',exact:true}).waitFor();
 for(const width of [1366,390]){
  await page.setViewportSize({width,height:900});await page.screenshot({path:`${output}/remote-${width}.png`,fullPage:true});
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),`overflow ${width}`);
 }
 await page.getByRole('link',{name:'CN001',exact:true}).click();
 await page.getByText('偏远费金额不符',{exact:false}).first().waitFor();
 await page.getByRole('button',{name:'创建复核记录',exact:true}).click();
 await page.locator('textarea').fill('合成凭证：偏远费合同12元、收费50元，请复核38元差额。');
 await page.getByRole('button',{name:'保存草稿',exact:true}).click();
 assert((await page.locator('textarea').inputValue()).includes('38元'));
 report.checks.push('普通所有者页面可查看中文归因并保存复核草稿');
 const duplicate=await run(await imported('CN002,2026-10-01,500,1,1,1,否,否\n','A,L3,CN002,BASE,500,1000\nB,L4,CN002,BASE,500,1000\n'));
 const d=duplicate.rows[0];assert.equal(d.expected,10);assert.equal(d.recoverable,0);assert.equal(d.eligible,false);assert.notEqual(d.status,'CLEAN');
 await page.goto(base+`/shipments/${duplicate.id}/CN002`);
 assert.equal(await page.getByRole('button',{name:'创建复核记录',exact:true}).count(),0);
 report.checks.push('跨账单应计费保持10、疑点阻止创建案件');report.duplicateRun=duplicate.id;
 const exported=await page.request.get(base+`/export/${remote.id}`);assert.equal(exported.status(),200);assert((await exported.text()).includes('CN001'));
 assert.deepEqual(report.errors,[]);report.status='PASS';
}catch(e){report.status='FAIL';report.error=e.stack;throw e}
finally{writeFileSync(output+'/result.json',JSON.stringify(report,null,2));await browser.close();console.log(output)}
