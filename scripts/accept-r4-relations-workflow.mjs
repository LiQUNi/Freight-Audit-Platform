import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';

const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d02_'+suffix,password=randomUUID();
const errors=[],report={base,output,synthetic:true,username,steps:[],errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n'
 +'CN001,2026-10-15,500,10,10,10,是,否\nCN002,2026-10-16,500,10,10,10,否,否\n';
const bills='账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,CN001,BASE,500,6960\nOCT1,L2,CN002,REMOTE,500,1500\n';
writeFileSync(output+'/warehouse.csv',warehouse);writeFileSync(output+'/bills.csv',bills);
const terms={carrier:'CN',contract:'C-D02',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
 from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
 firstCents:5600,stepCents:400,remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',
 remoteFeeCents:1200,peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
function seed(){
 const sql=`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(gen_random_uuid(),'user:${username}','CN','C-D02',date '2026-10-01',date '2026-10-31',5000,'${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`;
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',sql],{encoding:'utf8'});
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(20000);
 page.on('pageerror',e=>errors.push('pageerror: '+e.message));
 await page.goto(base+'/login');
 await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();
 await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.getByText('开始第一次运费核验').waitFor();
 report.steps.push('register+login');
 seed();report.steps.push('published contract seeded');
 await page.goto(base+'/relations');
 await page.locator('#relation-form').waitFor();
 await page.locator('#relation-form [name=name]').fill('D02 十月账单');
 await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
 await page.setInputFiles('#relation-form input[name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bills)});
 await page.locator('#relation-submit').click();
 await page.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'));
 const preview=await page.locator('#relation-preview').innerText();
 assert.match(preview,/2 票运单/);assert.match(preview,/2 条收费/);assert.match(preview,/合同版本：/);
 report.preview=preview;report.steps.push('preview');
 await page.screenshot({path:output+'/relations-preview-1366.png',fullPage:true});
 await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);
 await waitForPublishedInput(page);
 await page.waitForFunction(()=>document.body.textContent.includes('合同应收合计'));
 const detailText=await page.locator('#relation-detail').innerText();
 for(const expected of ['132.96','84.60','24.12','CN001','CN002','9.12','MISSING_BASE_CHARGE','UNAUTHORIZED_SURCHARGE'])
  assert.ok(detailText.includes(expected),'missing '+expected);
 const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow<=1,'1366 overflow '+overflow);
 report.detail={expectedTotal:'132.96',billedTotal:'84.60',overTotal:'24.12',overflow};
 report.steps.push('confirm+detail');
 await page.screenshot({path:output+'/relations-detail-1366.png',fullPage:true});
 await page.setViewportSize({width:390,height:844});
 await page.reload();
 await page.waitForFunction(()=>document.body.textContent.includes('合同应收合计'));
 const overflow390=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow390<=1,'390 overflow '+overflow390);
 report.overflow390=overflow390;
 await page.screenshot({path:output+'/relations-detail-390.png',fullPage:true});
 report.steps.push('390 detail');
 const viewer=await browser.newPage({locale:'zh-CN',viewport:{width:390,height:844}});
 await viewer.goto(base+'/login');
 await viewer.locator('[name=username]').fill('viewer');
 await viewer.locator('[name=password]').fill(users.viewer);
 await viewer.getByRole('button',{name:'登录',exact:true}).click();
 await viewer.goto(base+'/relations');
 await viewer.waitForFunction(()=>document.body.textContent.includes('复算记录'));
 assert.equal(await viewer.locator('#relation-form').count(),0);
 const viewerOverflow=await viewer.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(viewerOverflow<=1,'viewer overflow '+viewerOverflow);
 await viewer.screenshot({path:output+'/relations-viewer-390.png',fullPage:true});
 report.steps.push('viewer read-only 390');
}finally{
 await browser.close();
}
report.commit=execFileSync('git',['rev-parse','--short','HEAD'],{encoding:'utf8'}).trim();
save();
console.log(JSON.stringify({ok:true,output,steps:report.steps},null,2));
