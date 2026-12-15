import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),errors=[],pw=randomUUID();
const names=['a','b'].map(x=>'check_'+x+'_'+randomUUID().slice(0,8));
const report={base,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function visit(p,path){await p.goto(base+path);await p.locator('nav a.active').waitFor()}
async function click(p,name){await p.getByRole('button',{name,exact:true}).first().click()}
async function register(name){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:768}});
 p.setDefaultTimeout(10000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');
 await p.getByText('立即注册').click();
 for(const [key,val] of Object.entries({username:name,password:pw,confirmPassword:pw}))await p.locator('[name='+key+']').fill(val);
 await click(p,'注册');await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(pw);await click(p,'登录');await p.getByText('开始第一次运费核验').waitFor();return p;
}
async function start(p){
 await click(p,'运行对账');await p.waitForURL(/tasks\?run=/);
 const run=new URL(p.url()).searchParams.get('run');
 await p.locator('a[href="/results?run='+run+'"]').first().click({timeout:35000});
 await p.locator('tbody a').first().waitFor();return run;
}
async function download(p,locator){
 const [file]=await Promise.all([p.waitForEvent('download'),locator.click()]);
 return readFileSync(await file.path(),'utf8')
}
async function csrf(p){const s=await (await p.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken}}
try{
 const p=await register(names[0]);const headers=await csrf(p);const statuses={};
 for(const [name,expected,detail] of [['empty.pdf',400,'文本长度'],['broken.pdf',400,'无法读取'],['encrypted.pdf',400,'无法读取'],['scanned.pdf',400,'没有可读取'],['long.txt',400,'文本长度'],['oversize.txt',413,'大小']]){
 const response=await p.request.post(base+'/extract',{headers,multipart:{file:{name,mimeType:'application/octet-stream',buffer:readFileSync('fixtures/acceptance/'+name)}}});
 statuses[name]=response.status();assert.equal(response.status(),expected);const body=await response.json();assert(body.detail.includes(detail),name+' '+body.detail)
 }
 const html=await p.request.post(base+'/extract',{headers:{...headers,Accept:'text/html'},multipart:{file:{name:'broken.pdf',mimeType:'application/pdf',buffer:readFileSync('fixtures/acceptance/broken.pdf')}}});
 assert.equal(html.status(),400);assert((await html.text()).includes('返回导入页面'));
 const normal=await p.request.post(base+'/extract',{headers,multipart:{file:{name:'normal.pdf',mimeType:'application/pdf',buffer:readFileSync('fixtures/acceptance/normal.pdf')}}});
 assert.equal(normal.status(),503);assert((await normal.json()).detail.includes('DEEPSEEK_API_KEY'));
 report.statuses=statuses;report.htmlError=true;report.noKeyFallback=true;
 const fields={name:'XLSX acceptance',carrier:'CN',contract:'C1',divisor:'5000'};
 for(const [name,expected] of [['normal',200],['formula',400],['two-sheets',400],['decimal',400],['empty',400],['expanded-bomb',400]]){
 const response=await p.request.post(base+'/parcel/import',{headers,multipart:{...fields,
 rates:{name:'rates.csv',mimeType:'text/csv',buffer:Buffer.from('费率编号,起始日期,截止日期,首重分,续重分,偏远费分\nR1,2026-01-01,2026-12-31,2800,400,0')},
 warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from('运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-16,500,10,10,10,否,否')},
 bills:{name:name+'.xlsx',mimeType:'application/octet-stream',buffer:readFileSync('fixtures/acceptance/'+name+'.xlsx')}}});
 statuses[name+'.xlsx']=response.status();assert.equal(response.status(),expected,name+' '+await response.text())
 }
 report.passed=true;console.log('PDF, XLSX, upload limits and Chinese errors passed')
}finally{save();await browser.close()}

