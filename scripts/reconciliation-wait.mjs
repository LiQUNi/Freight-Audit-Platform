// Real ordinary-account reads; submission never substitutes for published results.
export async function waitForPublishedInput(page,input,timeout=300000){
 const id=input||new URL(page.url()).searchParams.get('input');
 if(!id)throw Error('缺少复算输入编号');
 await page.waitForFunction(async value=>{
  const response=await fetch('/api/relations/'+encodeURIComponent(value)+'?offset=0&limit=1');
  if(!response.ok)throw Error('复算状态读取失败 HTTP '+response.status);
  const data=await response.json();
  if(['FAILED','CANCELLED','INTERRUPTED'].includes(data.run?.status))throw Error(data.run.error||('复算未完成：'+data.run.status));
  return data.published&&data.run?.status==='COMPLETED';
 },id,{timeout});
 await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('批次 已完成'),null,{timeout});
}
