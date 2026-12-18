import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {spawn} from 'node:child_process';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';
assert(['S02-B','S02-C','S02-D','S03-D','S04'].includes(process.env.AUDIT_TASK));
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const username='async_ui_'+randomUUID().slice(0,8),password=randomUUID();
const report={synthetic:true,base,output,username,sha256:state.sha256,steps:[],polls:[],submissions:0,errors:[]};
const save=()=>writeFileSync(output+'/async.json',JSON.stringify(report,null,2));
let gate;
async function lockScheduler(){
 const child=spawn('docker',['exec','-i',state.container,'psql','-q','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-At'],{stdio:['pipe','pipe','pipe']});
 let text='';child.stderr.on('data',value=>{text+=value;});
 await new Promise((resolve,reject)=>{
  const timeout=setTimeout(()=>reject(Error('隔离调度锁未就绪')),15000);
  child.stdout.on('data',value=>{text+=value;if(text.includes('S02_UI_LOCKED')){clearTimeout(timeout);resolve();}});
  child.on('exit',code=>{clearTimeout(timeout);reject(Error('隔离调度锁退出 '+code));});
  child.stdin.write("begin;select pg_advisory_xact_lock(824701,2);select 'S02_UI_LOCKED';\n");
 });
 return ()=>{if(!child.stdin.destroyed)child.stdin.end('commit;\n');};
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});page.setDefaultTimeout(30000);
 page.on('pageerror',error=>report.errors.push(error.message));
 page.on('request',request=>{if(request.url().includes('/api/relations/runs/'))report.polls.push({url:request.url(),time:Date.now()});if(request.url().endsWith('/recalculate')&&request.method()==='POST')report.submissions++;});
 await page.goto(base+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);await page.getByRole('button',{name:'登录',exact:true}).click();await page.locator('nav').waitFor();
 const csrf=async()=>{const value=await(await page.request.get(base+'/api/session')).json();return {[value.csrfHeader]:value.csrfToken};};
 const post=async(path,data)=>{const response=await page.request.post(base+path,{headers:await csrf(),...(data?{data}:{})});assert.equal(response.status(),200,await response.text());return response.json();};
 const tariff=await post('/api/tariffs',{carrier:'CN',contract:'C-ASYNC-UI',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'});
 for(const action of ['submit','approve','publish'])await post('/api/tariffs/'+tariff.id+'/'+action);
 await page.goto(base+'/relations');await page.locator('#relation-form [name=name]').fill('S02 异步页面合成输入');
 await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#relation-form [name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from('运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nASYNCUI1,2026-10-15,500,10,10,10,否,否\n')});
 await page.setInputFiles('#relation-form [name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from('账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,ASYNCUI1,BASE,500,6960\n')});
 await page.locator('#relation-submit').click();await page.locator('#relation-preview').getByText(/1 票运单/).waitFor();await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);await waitForPublishedInput(page);report.input=new URL(page.url()).searchParams.get('input');
 report.steps.push('普通账号导入后由真实worker完成发布');
 gate=await lockScheduler();
 const submitted=page.waitForResponse(response=>response.url().endsWith('/recalculate')&&response.request().method()==='POST');
 await page.locator('.recalc-form button').click();const response=await submitted;assert.equal(response.status(),202);const body=await response.json();report.run=body.runs[0];
 await page.waitForFunction(()=>document.querySelector('.run-state')?.textContent.includes('排队中'));
 assert.match(await page.locator('#relation-detail').innerText(),/60.48/);assert.match(await page.locator('#message').innerText(),/已提交/);
 await page.screenshot({path:output+'/queued-old-published-1366.png',fullPage:true});report.steps.push('202后显示排队，旧发布金额仍可见');
 let failed=false;
 await page.route('**/api/relations/runs/*',async route=>{if(!failed){failed=true;await route.abort('failed');}else await route.continue();});
 const retry=page.getByRole('button',{name:'重试读取任务状态',exact:true});await retry.waitFor();
 assert.match(await page.locator('#message').innerText(),/任务状态读取失败/);
 const stopped=report.polls.length;await page.waitForTimeout(2400);assert.equal(report.polls.length,stopped,'network error stops automatic polling');
 await retry.click();await page.waitForFunction(()=>document.querySelector('#relation-tasks')?.textContent.includes('排队中'));
 assert.equal(report.submissions,1,'retry only reads, never resubmits');report.steps.push('真实网络中断、中文提示、停止轮询及手工读取重试');
 await page.reload();await page.waitForFunction(()=>document.querySelector('.run-state')?.textContent.includes('排队中'));
 await page.setViewportSize({width:390,height:844});assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth)<=1);
 await page.screenshot({path:output+'/queued-refresh-390.png',fullPage:true});report.steps.push('刷新和390宽度保留后台状态');
 gate();gate=null;await waitForPublishedInput(page);
 const terminal=report.polls.length;await page.waitForTimeout(6000);const settled=report.polls.length;await page.waitForTimeout(1500);assert.equal(report.polls.length,settled,'terminal polling stops');
 report.terminalPolls=settled-terminal;assert.equal(report.submissions,1);report.steps.push('最终完成后停止轮询，无自动重复提交');report.passed=true;
}catch(error){report.failure=error.message;throw error;}
finally{if(gate)gate();await browser.close();save();}
