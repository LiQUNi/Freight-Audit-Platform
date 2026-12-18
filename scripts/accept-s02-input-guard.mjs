import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';

assert(['S02-A','S02-B','S02-C','S02-D','S03-D','S04'].includes(process.env.AUDIT_TASK));
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const username='s02_'+randomUUID().slice(0,8),password=randomUUID(),errors=[];
const report={base,output,synthetic:true,username,steps:[],api:[],errors,jarSha256:state.sha256};
const save=()=>writeFileSync(output+'/guard.json',JSON.stringify(report,null,2));
const sql=text=>execFileSync('docker',['exec',state.container,'psql','-q','-U','freight','-d',state.database,
 '-v','ON_ERROR_STOP=1','-Atc',text],{encoding:'utf8'}).trim();
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-15,500,10,10,10,否,否\n';
const bills='账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,CN001,BASE,500,6960\n';
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(30000);page.on('pageerror',error=>errors.push(error.message));
 await page.goto(base+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.locator('nav').waitFor();report.steps.push('普通账号注册登录');
 const headers=async()=>{const session=await (await page.request.get(base+'/api/session')).json();return {[session.csrfHeader]:session.csrfToken};};
 const post=async(path,data,expected=200)=>{
  const response=await page.request.post(base+path,{headers:await headers(),...(data?{data}:{})});
  assert.equal(response.status(),expected,path+' '+await response.text());return response;
 };
 const terms={carrier:'CN',contract:'C-S02',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
  from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,
  first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,
  peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
 const tariff=(await (await post('/api/tariffs',terms)).json()).id;
 for(const action of ['submit','approve','publish'])await post('/api/tariffs/'+tariff+'/'+action);
 report.steps.push('普通账号经真实 API 录入、送审、复核并发布合同');
 async function fill(billContent){
  await page.goto(base+'/relations');await page.locator('#relation-form').waitFor();
  await page.locator('#relation-form [name=name]').fill('S02 合成数据源事实互斥');
  await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
  await page.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
  await page.setInputFiles('#relation-form input[name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(billContent)});
  await page.locator('#relation-submit').click();
  await page.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'));
 }
 await fill(bills);await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('结果已原子发布'));
 const input=new URL(page.url()).searchParams.get('input');
 const published=sql(`select published_run_id from parcel_input_revision where id='${input}' and space='user:${username}'`);
 // Controlled isolated fault state: A still has a synchronous HTTP contract.
 // Copy the fully persisted dependency/request record, never invent its digest.
 const queued=sql(`insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,input_manifest,request_actor,request_organization_role,request_kind)
  select gen_random_uuid(),dataset_id,'QUEUED',rule_version,as_of_date,initiated_by,space,input_revision_id,
  input_digest,implementation_id,total_units,input_manifest,request_actor,request_organization_role,request_kind
  from audit_run where id='${published}' and space='user:${username}' returning id`);
 const countBefore=sql(`select count(*) from dataset where space='user:${username}'`);
 await fill(bills.replace('6960','7060'));
 const conflict=page.waitForResponse(r=>r.url().endsWith('/api/relations/import'));
 await page.locator('#relation-submit').click();assert.equal((await conflict).status(),409);
 await page.locator('#message').filter({hasText:'复算'}).waitFor();
 assert.equal(sql(`select count(*) from dataset where space='user:${username}'`),countBefore);
 assert.equal(sql(`select count(*) from charge_revision where space='user:${username}'`),'1');
 report.steps.push('相关收费修订在页面显示中文 409，数据集及收费无部分写入');
 await page.screenshot({path:output+'/source-conflict-1366.png',fullPage:true});
 const withdraw=await post('/api/tariffs/'+tariff+'/withdraw',undefined,409);
 report.api.push({action:'withdraw while queued',status:409,body:await withdraw.json()});
 await page.goto(base+'/relations?input='+input);await page.locator('#relation-cancel').waitFor();
 assert.match(await page.locator('#relation-detail').innerText(),/60\.48/);
 await page.setViewportSize({width:390,height:844});await page.screenshot({path:output+'/queued-old-result-390.png',fullPage:true});
 const cancelled=page.waitForResponse(r=>r.url().endsWith('/cancel'));
 await page.locator('#relation-cancel').click();assert.equal((await cancelled).status(),200);
 await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('批次 已取消'));
 assert.equal(sql(`select status from audit_run where id='${queued}'`),'CANCELLED');
 assert.equal(sql(`select published_run_id from parcel_input_revision where id='${input}'`),published);
 report.steps.push('旧发布金额可见，普通账号取消排队任务且发布指针保持');
 await fill(bills.replace('6960','7060'));await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('批次 已完成'));
 assert.equal(sql(`select count(*) from charge_revision where space='user:${username}'`),'2');
 await post('/api/tariffs/'+tariff+'/withdraw');
 report.steps.push('取消后收费修订可正常提交复算，合同撤回恢复可用');
 assert.deepEqual(errors,[]);report.passed=true;
}catch(error){report.passed=false;report.error=error.message;throw error;}
finally{save();await browser.close();}
console.log(JSON.stringify({ok:report.passed,output,steps:report.steps}));
