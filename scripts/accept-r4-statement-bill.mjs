import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {base,output} from './isolated.mjs';

const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d12_stmt_'+suffix,password=randomUUID();
const errors=[],report={base,output,synthetic:true,username,steps:[],errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
const statement='bill,tracking,base_line,base_cents,supp_line,supp_cents,supp_ref,credit_line,credit_cents,credit_ref,currency,weight_g\n'
 +'STATEMENT-U-1,CNSTMT1,L1,6960,L2,300,L1,L3,-100,L1,CNY,1200\n';
writeFileSync(output+'/statement.csv',statement);
const terms={carrier:'CN',contract:'C-D12-STMT',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
 from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
 firstCents:5600,stepCents:400,remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',
 remoteFeeCents:1200,peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
function seed(){
 const sql=`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(gen_random_uuid(),'user:${username}','CN','C-D12-STMT',date '2026-10-01',date '2026-10-31',5000,'${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`;
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',sql],{encoding:'utf8'});
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(30000);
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
 await page.locator('#bill-statement-upload').waitFor();
 await page.locator('#bill-statement-upload [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#bill-statement-upload input[name=file]',{name:'statement.csv',mimeType:'text/csv',buffer:Buffer.from(statement)});
 await page.locator('#bill-statement-submit').click();
 await page.waitForFunction(()=>document.querySelector('#bill-detail')?.textContent.includes('STATEMENT-U-1'));
 const detail=await page.locator('#bill-detail').innerText();
 assert.ok(detail.includes('STATEMENT-U-1'),'missing statement id');
 const amounts=await page.locator('#bill-lines input[data-field=amountCents]').evaluateAll(els=>els.map(el=>el.value));
 assert.deepEqual(amounts,['6960','300','-100'],'mapped amounts');
 const trackings=await page.locator('#bill-lines input[data-field=tracking]').evaluateAll(els=>els.map(el=>el.value));
 assert.deepEqual(trackings,['CNSTMT1','CNSTMT1','CNSTMT1'],'mapped tracking');
 const notes=await page.locator('#bill-lines input[data-field=note]').evaluateAll(els=>els.map(el=>el.value));
 for(const expected of ['基础费列原值','补收列原值','冲销列原值'])
  assert.ok(notes.some(note=>note.includes(expected)),'missing '+expected);
 report.detail=detail.slice(0,2000);report.amounts=amounts;report.steps.push('statement mapped and reviewed');
 await page.screenshot({path:output+'/statement-detail-1366.png',fullPage:true});
 const overflow1366=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow1366<=1,'1366 overflow '+overflow1366);
 await page.setInputFiles('#bill-statement-upload input[name=file]',{name:'statement.csv',mimeType:'text/csv',buffer:Buffer.from(statement)});
 await page.locator('#bill-statement-submit').click();
 await page.waitForFunction(()=>document.querySelector('#bill-statement-status')?.textContent.includes('该文件已接收'));
 const duplicate=await page.locator('#bill-statement-status').innerText();
 assert.match(duplicate,/该文件已接收：STATEMENT-U-1/);
 report.duplicate=duplicate;report.steps.push('duplicate upload is idempotent');
 await page.setViewportSize({width:390,height:844});
 await page.reload();
 await page.waitForFunction(()=>document.querySelector('#bill-statement-upload'));
 const overflow390=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow390<=1,'390 overflow '+overflow390);
 report.overflow={width1366:overflow1366,width390:overflow390};
 await page.screenshot({path:output+'/statement-390.png',fullPage:true});
 report.steps.push('390 viewport');
 report.passed=true;
}catch(e){
 errors.push(e.message);report.error=e.stack;
 throw e;
}finally{
 save();await browser.close();
}
