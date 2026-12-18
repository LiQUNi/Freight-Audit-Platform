import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {readFileSync} from 'node:fs';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';

const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d03_'+suffix,password=randomUUID(),readonly='d03view_'+suffix;
const errors=[],report={base,output,synthetic:true,username,steps:[],errors};
const diagnostics=[];report.http=[];
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-15,500,10,10,10,否,否\n';
const october='账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,CN001,BASE,500,600\n';
const november='账单号,行号,运单号,费目,计费克,收费分\nNOV1,L1,CN001,SUPPLEMENT:OCT1/L1,500,400\n';
const december='账单号,行号,运单号,费目,计费克,收费分\nDEC1,L1,CN001,BASE,500,1000\n';
writeFileSync(output+'/warehouse.csv',warehouse);
writeFileSync(output+'/october.csv',october);
writeFileSync(output+'/november.csv',november);
writeFileSync(output+'/december.csv',december);
const terms={carrier:'CN',contract:'C-D03',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
 from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
 firstCents:1000,stepCents:0,remoteAuthorized:false,remoteCondition:'',
 remoteFeeCents:0,peakBps:0,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
function seed(){
 const sql=`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(gen_random_uuid(),'user:${username}','CN','C-D03',date '2026-10-01',date '2026-10-31',5000,'${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`;
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',sql],{encoding:'utf8'});
}
async function importInput(page,name,bills){
 await page.goto(base+'/relations');
 await page.locator('#relation-form').waitFor();
 await page.locator('#relation-form [name=name]').fill(name);
 await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
 await page.setInputFiles('#relation-form input[name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bills)});
 await page.locator('#relation-submit').click();
 await page.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'));
 const preview=await page.locator('#relation-preview').innerText();
 assert.match(preview,/1 票运单/);
 await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);
 await waitForPublishedInput(page);
 await page.waitForFunction(()=>document.body.textContent.includes('调整后净计费'));
 return preview;
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(20000);
 page.on('pageerror',e=>errors.push('pageerror: '+e.message));
 page.on('response',response=>{
  if(response.request().method()!=='POST'||!response.url().includes('/api/relations/'))return;
  diagnostics.push((async()=>{
   let data={};try{data=await response.json();}catch{}
   report.http.push({at:new Date().toISOString(),url:response.url(),status:response.status(),
    id:data.id,run:data.run,runs:data.runs,state:data.status,detail:data.detail});save();
  })());
 });
 await page.goto(base+'/login');
 await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();
 await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.getByText('开始第一次运费核验').waitFor();
 report.steps.push('register+login');
 seed();
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',
  `insert into app_user(username,password_hash,role,space) select '${readonly}',password_hash,'VIEWER','user:${username}' from app_user where username='viewer'`],{encoding:'utf8'});
 report.steps.push('published contract seeded');

 const octoberPreview=await importInput(page,'D03 十月基础费',october);
 const octoberText=await page.locator('#relation-detail').innerText();
 assert.ok(octoberText.includes('合同应收合计')&&octoberText.includes('10.00'),'october expected');
 assert.ok(octoberText.includes('6.00')&&octoberText.includes('少收'),'october underbilled');
 report.october={preview:octoberPreview,detail:octoberText};
 report.steps.push('october imported');
 await page.screenshot({path:output+'/adjustment-october-1366.png',fullPage:true});

 const novemberPreview=await importInput(page,'D03 十一月补收',november);
 const pendingText=await page.locator('#relation-detail').innerText();
 assert.ok(pendingText.includes('补收 / 冲销待关联'),'adjustment panel');
 assert.ok(pendingText.includes('待关联原收费 OCT1/L1')||pendingText.includes('OCT1 / L1'),'proposed original');
 await page.locator('.adjust-form input[name=reason]').fill('补收对应十月基础费，确认关联');
 const adjustmentSubmitted=page.waitForResponse(response=>response.url().includes('/api/relations/adjustments/')&&response.url().endsWith('/confirm')&&response.request().method()==='POST');
 await page.locator('.adjust-form button[value=confirm]').click();
 const adjustmentResponse=await adjustmentSubmitted;assert.equal(adjustmentResponse.status(),202);
 const adjustmentCommand=await adjustmentResponse.json();assert.equal(adjustmentCommand.runs.length,2);
 report.adjustmentRuns=adjustmentCommand.runs;
 await page.waitForFunction(()=>document.body.textContent.includes('已关联生效'),null,{timeout:20000});
 await waitForPublishedInput(page,undefined,undefined,adjustmentCommand.runs);
 const confirmedText=await page.locator('#relation-detail').innerText();
 assert.ok(confirmedText.includes('已关联生效'),'adjustment confirmed');
 assert.ok(confirmedText.includes('调整后净计费')&&confirmedText.includes('10.00 元'),'net billing 10');
 assert.ok(confirmedText.includes('0 条 / 0.00 元'),'no disputable after adjustment');
 report.november={preview:novemberPreview,pending:pendingText,confirmed:confirmedText};
 report.steps.push('cross-statement supplement confirmed');
 await page.screenshot({path:output+'/adjustment-confirmed-1366.png',fullPage:true});

 const decemberPreview=await importInput(page,'D03 十二月重复基础费',december);
 const duplicatePending=await page.locator('#relation-detail').innerText();
 assert.ok(duplicatePending.includes('疑似重复收费'),'duplicate panel');
 assert.ok(duplicatePending.includes('疑似重复'),'duplicate conclusion');
 await page.locator('.duplicate-form input[name=reason]').fill('与十月基础费为同一收费的重复列支');
 const duplicateSubmitted=page.waitForResponse(response=>response.url().includes('/api/relations/duplicates/')&&response.url().endsWith('/review')&&response.request().method()==='POST');
 await page.locator('.duplicate-form button[value=CONFIRMED]').click();
 const duplicateResponse=await duplicateSubmitted;assert.equal(duplicateResponse.status(),202);
 const duplicateCommand=await duplicateResponse.json();assert.equal(duplicateCommand.runs.length,3);
 report.duplicateRuns=duplicateCommand.runs;
 await page.waitForFunction(()=>document.body.textContent.includes('已确认重复'),null,{timeout:20000});
 await waitForPublishedInput(page,undefined,undefined,duplicateCommand.runs);
 const duplicateConfirmed=await page.locator('#relation-detail').innerText();
 assert.ok(duplicateConfirmed.includes('已确认重复'),'duplicate confirmed');
 assert.ok(duplicateConfirmed.includes('1 条 / 10.00 元'),'disputable duplicate amount');
 assert.ok(duplicateConfirmed.includes('调整后净计费')&&duplicateConfirmed.includes('20.00 元'),'net billing 20');
 report.december={preview:decemberPreview,pending:duplicatePending,confirmed:duplicateConfirmed};
 report.steps.push('cross-statement duplicate confirmed');
 const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow<=1,'1366 overflow '+overflow);
 report.overflow1366=overflow;
 await page.screenshot({path:output+'/duplicate-confirmed-1366.png',fullPage:true});
 const decemberUrl=page.url();

 await page.setViewportSize({width:390,height:844});
 await page.reload();
 await page.waitForFunction(()=>document.body.textContent.includes('已确认重复'));
 const overflow390=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow390<=1,'390 overflow '+overflow390);
 report.overflow390=overflow390;
 await page.screenshot({path:output+'/duplicate-confirmed-390.png',fullPage:true});
 report.steps.push('1366+390 detail');

 const viewer=await browser.newPage({locale:'zh-CN',viewport:{width:390,height:844}});
 await viewer.goto(base+'/login');
 await viewer.locator('[name=username]').fill(readonly);
 await viewer.locator('[name=password]').fill(users.viewer);
 await viewer.getByRole('button',{name:'登录',exact:true}).click();
 await viewer.waitForFunction(()=>!location.pathname.endsWith('/login'));
 await viewer.goto(decemberUrl);
 await viewer.waitForFunction(()=>document.body.textContent.includes('调整后净计费'));
 await viewer.waitForFunction(()=>document.body.textContent.includes('已确认重复'));
 report.decemberUrl=decemberUrl;
 report.viewerText=await viewer.locator('#relation-detail').innerText();
 assert.equal(await viewer.locator('.adjust-form').count(),0);
 assert.equal(await viewer.locator('.duplicate-form').count(),0);
 assert.equal(await viewer.locator('.recalc-form').count(),0);
 const viewerOverflow=await viewer.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(viewerOverflow<=1,'viewer overflow '+viewerOverflow);
 await viewer.screenshot({path:output+'/viewer-readonly-390.png',fullPage:true});
 report.steps.push('viewer read-only 390');
}catch(error){
 await Promise.all(diagnostics);
 report.failure={message:error.message};
 const pages=browser.contexts().flatMap(context=>context.pages());
 if(pages[0]){
  report.failure.url=pages[0].url();
  report.failure.text=await pages[0].locator('body').innerText().catch(()=> '页面已关闭');
  await pages[0].screenshot({path:output+'/failure.png',fullPage:true}).catch(()=>{});
 }
 save();throw error;
}finally{
 await browser.close();
}
report.commit=execFileSync('git',['rev-parse','--short','HEAD'],{encoding:'utf8'}).trim();
save();
console.log(JSON.stringify({ok:true,output,steps:report.steps},null,2));
