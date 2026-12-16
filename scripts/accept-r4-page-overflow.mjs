import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),page=await browser.newPage({locale:'zh-CN'}),pw=randomUUID();
const report={base,routes:{},errors:[]};
page.on('pageerror',e=>report.errors.push(e.message));
await page.goto(base+'/login');await page.getByText('立即注册').click();
const name='check_overflow_'+randomUUID().slice(0,8);
for(const [k,v] of Object.entries({username:name,password:pw,confirmPassword:pw}))await page.locator('[name='+k+']').fill(v);
await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
await page.locator('[name=password]').fill(pw);await page.getByRole('button',{name:'登录',exact:true}).click();
await page.getByText('开始第一次运费核验').waitFor();
await page.goto(base+'/organizations');await page.fill('[name=name]','溢出检查企业');await page.getByRole('button',{name:'创建并切换',exact:true}).click();
await page.getByText('当前空间 · 溢出检查企业').waitFor();
const routes=['/','/carriers','/tariffs','/rates','/warehouse','/upload','/bills','/tasks','/results','/relations','/cases','/claims','/history','/recovery','/alerts','/traces','/analysis','/organizations'];
for(const width of [1366,390]){
 await page.setViewportSize({width,height:900});
 for(const route of routes){
  await page.goto(base+route);await page.locator('nav a.active').waitFor();
  await page.waitForTimeout(150);
  const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
  report.routes[width+route]=overflow;
  assert.ok(overflow<=1,width+route+' overflow '+overflow);
 }
}
assert.deepEqual(report.errors,[]);report.status='PASS';
writeFileSync(output+'/overflow.json',JSON.stringify(report,null,2));
await browser.close();console.log('overflow sweep passed');
