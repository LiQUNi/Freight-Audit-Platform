import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),errors=[],pw=randomUUID();
const names=['a','b','c'].map(x=>'check_'+x+'_'+randomUUID().slice(0,8));
const report={base,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function visit(p,path){const r=await p.goto(base+path);await p.locator('nav a.active').waitFor({timeout:4000}).catch(async e=>{console.log(r.status(),p.url(),(await p.locator('body').innerText()).slice(0,280));throw e})}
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

async function create(p,name){
 await visit(p,'/organizations');await p.fill('[name=name]',name);
 await click(p,'创建并切换');await p.getByText('当前空间 · '+name).waitFor()
}
async function post(p,path,form){
 return p.request.post(base+path,{form,headers:await csrf(p)})
}
try{
 const [a,b,c]=await Promise.all(names.map(register));
 await create(a,'测试企业甲');await create(c,'测试企业乙');
 const before=await csrf(b);
 await a.fill('[name=username]',names[1]);await click(a,'生成邀请码');
 const code=(await a.locator('#invite').getByText(/邀请码/).or(a.locator('#invite:not(:empty)')).first().innerText()).split(' ').at(-1);
 assert.equal((await post(c,'/api/organizations/join',{code})).status(),400);
 await visit(b,'/organizations');await b.fill('[name=code]',code);await click(b,'加入并切换');
 await b.getByText('当前空间 · 测试企业甲').waitFor();
 assert.equal((await post(b,'/api/organizations/join',{code})).status(),400);
 assert.equal((await b.request.post(base+'/datasets/sample',{headers:before,form:{kind:'PARCEL'}})).status(),403);
 assert.equal((await post(b,'/api/organizations/invite',{username:names[2],role:'LOGISTICS'})).status(),403);
 await visit(b,'/');await click(b,'导入中美小包合成样例');const id=await start(b);
 assert.equal((await a.request.get(base+'/api/results/'+id)).status(),200);
 assert.equal((await c.request.get(base+'/api/results/'+id)).status(),404);
 const org=(await (await a.request.get(base+'/api/organizations')).json()).current;
 assert.equal((await post(c,'/api/organizations/switch',{space:org})).status(),403);
 await a.reload();a.once('dialog',d=>d.accept());await click(a,'移除');
 await a.waitForResponse(r=>r.url().endsWith('/api/organizations')&&r.request().method()==='GET');
 assert.equal((await b.request.get(base+'/api/results/'+id)).status(),403);
 assert.deepEqual(errors,[]);report.passed=true;report.checks=['invite','wrong recipient','invite reuse','csrf rotation','role boundary','same enterprise','other enterprise','unauthorized switch','revocation'];console.log('organizations passed');
}finally{save();await browser.close()}
