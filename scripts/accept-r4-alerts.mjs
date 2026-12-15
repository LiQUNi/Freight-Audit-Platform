import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {base,output} from './isolated.mjs';

// D10 browser acceptance: a real OCR failure lands in the alert inbox, can be
// acknowledged and resolved, and the same business id resolves its trace.
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d10_'+suffix,password=randomUUID();
const errors=[],report={base,output,synthetic:true,username,steps:[],errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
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
 await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.waitForURL(url=>!url.pathname.startsWith('/login'));
 await page.locator('nav').waitFor();
 report.steps.push('register+login');
 // A corrupt receipt goes through the ordinary upload entry and fails extraction.
 await page.goto(base+'/tariffs');
 await page.locator('#contractPdf').waitFor();
 await page.locator('#contractPdf [type=file]').setInputFiles({name:'broken-contract.pdf',mimeType:'application/pdf',
  buffer:Buffer.from('%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n')});
 const uploaded=page.waitForResponse(response=>response.url().endsWith('/api/tariffs/uploads')&&response.request().method()==='POST');
 await page.locator('#contractPdf button').click();
 const task=await (await uploaded).json();
 report.uploadResponse=task;
 report.taskId=task.taskId;
 console.log('UPLOAD '+JSON.stringify(task));save();
 let status='QUEUED',lastBody='';
 for(let attempt=0;attempt<60&&status!=='FAILED'&&status!=='READY';attempt++){
  await page.waitForTimeout(1000);
  const response=await page.request.get(base+'/api/tariffs/uploads/'+task.taskId);
  lastBody=await response.text();
  try{status=JSON.parse(lastBody).status}catch{status=undefined}
 }
 assert.equal(status,'FAILED','corrupt receipt must fail extraction: '+lastBody);
 report.steps.push('corrupt receipt failed extraction');
 // The failure is visible in the durable alert inbox.
 await page.goto(base+'/alerts');
 await page.locator('#root table').first().waitFor();
 await page.waitForFunction(id=>[...document.querySelectorAll('#root tbody tr')].some(row=>row.textContent.includes(id)),
  task.taskId,{timeout:30000});
 const rowState=()=>page.evaluate(id=>[...document.querySelectorAll('#root tbody tr')]
  .find(row=>row.textContent.includes(id))?.textContent||'',task.taskId);
 assert.match(await rowState(),/待处理/,'open alert');
 report.steps.push('alert inbox shows the failure');
 await page.screenshot({path:output+'/alerts-open-1366.png',fullPage:true});
 await page.locator('[data-ack]').first().click();
 await page.waitForFunction(id=>{
  const row=[...document.querySelectorAll('#root tbody tr')].find(item=>item.textContent.includes(id));
  return row&&row.textContent.includes('已确认');
 },task.taskId,{timeout:30000});
 report.steps.push('alert acknowledged');
 await page.locator('[data-resolve]').first().click();
 await page.waitForFunction(id=>{
  const row=[...document.querySelectorAll('#root tbody tr')].find(item=>item.textContent.includes(id));
  return row&&row.textContent.includes('已恢复');
 },task.taskId,{timeout:30000});
 report.steps.push('alert resolved');
 await page.screenshot({path:output+'/alerts-resolved-1366.png',fullPage:true});
 // The same business id returns its events and the resolved alert.
 await page.goto(base+'/traces?business='+task.taskId);
 await page.locator('#trace-form').waitFor();
 await page.waitForFunction(id=>document.body.textContent.includes(id),task.taskId);
 const trace=await page.locator('#root').innerText();
 assert.match(trace,/DOCUMENT_TASK_/,'task events');
 assert.match(trace,/已恢复/,'resolved alert in trace');
 report.steps.push('business id trace');
 for(const width of [1366,390]){
  await page.setViewportSize({width,height:900});
  await page.goto(base+'/alerts');
  await page.locator('#root table').first().waitFor();
  const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
  assert.ok(overflow<=1,width+' overflow '+overflow);
  await page.screenshot({path:output+'/alerts-'+width+'.png',fullPage:true});
  if(width===1366)report.overflow1366=overflow;else report.overflow390=overflow;
 }
 // A viewer sees the inbox but no destructive actions.
 const viewer=await browser.newPage({locale:'zh-CN',viewport:{width:390,height:844}});
 await viewer.goto(base+'/login');
 await viewer.locator('[name=username]').fill('viewer');
 await viewer.locator('[name=password]').fill(users.viewer);
 await viewer.getByRole('button',{name:'登录',exact:true}).click();
 await viewer.waitForURL(url=>!url.pathname.startsWith('/login'));
 await viewer.goto(base+'/alerts');
 await viewer.locator('#root table').first().waitFor();
 assert.equal(await viewer.locator('[data-ack]').count(),0,'viewer cannot acknowledge');
 assert.equal(await viewer.locator('[data-resolve]').count(),0,'viewer cannot resolve');
 const viewerOverflow=await viewer.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(viewerOverflow<=1,'viewer 390 overflow '+viewerOverflow);
 report.steps.push('viewer read-only');
 await viewer.screenshot({path:output+'/alerts-viewer-390.png',fullPage:true});
}finally{
 await browser.close();
}
report.sha256=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,'')).sha256;
report.commit=execFileSync('git',['rev-parse','--short','HEAD'],{encoding:'utf8'}).trim();
save();
console.log(JSON.stringify({ok:true,output,steps:report.steps},null,2));
