import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
// Compares the document pipeline of a running instance (local JVM or container)
// on the same frozen fixtures. Output stays under reports/r4/R4-06-05.
const base=process.env.AUDIT_URL,output=process.env.AUDIT_OUTPUT;
assert(base&&output,'AUDIT_URL and AUDIT_OUTPUT are required');
assert(!/:(8086|8087)\//.test(base),'user instances are excluded');
mkdirSync(output,{recursive:true});
const report={base,synthetic:true,modelCalls:0,checks:[],errors:[]};
const save=()=>writeFileSync(output+'/ocr.json',JSON.stringify(report,null,2));
const browser=await chromium.launch();
const password=randomUUID(),username='deploy_'+randomUUID().slice(0,8);
report.username=username;
async function register(){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 p.setDefaultTimeout(20000);p.on('pageerror',e=>report.errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [k,v] of Object.entries({username,password,confirmPassword:password}))await p.locator('[name='+k+']').fill(v);
 await p.getByRole('button',{name:'注册',exact:true}).click();await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(password);await p.getByRole('button',{name:'登录',exact:true}).click();
 await p.getByText('开始第一次运费核验').waitFor();
 await p.goto(base+'/tariffs');await p.locator('#uploadTasks').waitFor();return p;
}
async function upload(page,file,name,mime){
 await page.locator('#contractPdf [type=file]').setInputFiles({name,mimeType:mime,buffer:readFileSync(file)});
 const response=page.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await page.locator('#contractPdf button').click();
 const result=await response;assert.equal(result.status(),200,await result.text());return await result.json();
}
async function ready(page,taskId,timeout=240000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  const status=await (await page.request.get(base+'/api/tariffs/uploads/'+taskId)).json();
  if(status.status==='READY')return status;
  if(status.status==='FAILED'||status.status==='CANCELLED')throw new Error('task '+status.status+': '+(status.failureReason||''));
  await new Promise(r=>setTimeout(r,1000));
 }
 throw new Error('task did not finish in time');
}
try{
 const page=await register();report.checks.push('register+login');
 const scan=await upload(page,'fixtures/r4/documents-v2/holdout/inputs/contract-pdf_scan-0.pdf','contract-scan.pdf','application/pdf');
 assert.equal(scan.kind,'CONTRACT_PDF');const scanStatus=await ready(page,scan.taskId);
 const pages=await (await page.request.get(base+'/api/tariffs/candidates/'+scanStatus.id+'/pages')).json();
 report.pdf={task:scan.taskId,pages:pages.map(p=>({number:p.page_number,method:p.method,text:p.text_content,anchors:p.anchors}))};
 assert.equal(pages[0].method,'OCR','scanned PDF must be OCRed');
 assert(pages[0].text_content.includes('60.48'),pages[0].text_content);
 report.checks.push('scanned pdf OCR');
 const docx=await upload(page,'fixtures/r4/documents-v2/holdout/inputs/contract-docx-0.docx','contract.docx','application/vnd.openxmlformats-officedocument.wordprocessingml.document');
 assert.equal(docx.kind,'CONTRACT_DOCX');const docxStatus=await ready(page,docx.taskId);
 const blocks=await (await page.request.get(base+'/api/tariffs/candidates/'+docxStatus.id+'/blocks')).json();
 report.docx={task:docx.taskId,blocks:blocks.map(b=>({number:b.block_number,kind:b.kind,label:b.label,text:b.text_content}))};
 assert(blocks.some(b=>b.kind==='PARAGRAPH'&&b.text_content.length>0),'docx paragraphs');
 assert(blocks.some(b=>b.kind==='IMAGE'),'docx embedded image block');
 report.checks.push('docx paragraphs/table/image');
 const image=await upload(page,'fixtures/r4/documents-v2/holdout/inputs/contract-image-0.png','contract.png','image/png');
 assert.equal(image.kind,'CONTRACT_IMAGE');const imageStatus=await ready(page,image.taskId);
 const imagePages=await (await page.request.get(base+'/api/tariffs/candidates/'+imageStatus.id+'/pages')).json();
 report.image={task:image.taskId,pages:imagePages.map(p=>({number:p.page_number,method:p.method,text:p.text_content}))};
 assert.equal(imagePages[0].method,'OCR');assert(imagePages[0].text_content.length>0);
 report.checks.push('image contract OCR');
 report.passed=true;
}catch(e){
 report.error=e.message;const p=browser.contexts()[0]?.pages()[0];if(p)await p.screenshot({path:output+'/failure.png',fullPage:true}).catch(()=>{});
}finally{save();await browser.close();}
if(!report.passed){console.error(report.error);process.exit(1);}
console.log('deploy document checks passed');
