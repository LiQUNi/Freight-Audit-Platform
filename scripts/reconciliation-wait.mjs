// Real ordinary-account reads; submission never substitutes for published results.
export async function waitForPublishedInput(page,input,timeout=300000,submittedRuns){
 const id=input||new URL(page.url()).searchParams.get('input');
 if(!id)throw Error('缺少复算输入编号');
 const runs=[...new Set(submittedRuns||(new URL(page.url()).searchParams.get('runs')||'').split(',').filter(Boolean))];
 if(runs.some(run=>!/^[0-9a-f-]{36}$/i.test(run)))throw Error('复算任务编号无效');
 await page.waitForFunction(async ({value,runs})=>{
  const response=await fetch('/api/relations/'+encodeURIComponent(value)+'?offset=0&limit=1');
  if(!response.ok)throw Error('复算状态读取失败 HTTP '+response.status);
  const data=await response.json();
  if(['FAILED','CANCELLED','INTERRUPTED'].includes(data.run?.status))throw Error(data.run.error||('复算未完成：'+data.run.status));
  for(const run of runs){
   const status=await fetch('/api/relations/runs/'+encodeURIComponent(run));
   if(!status.ok)throw Error('受影响复算状态读取失败 HTTP '+status.status);
   const state=await status.json();
   if(['FAILED','CANCELLED','INTERRUPTED'].includes(state.status))throw Error(state.error||('受影响复算未完成：'+state.status));
   if(state.status!=='COMPLETED')return false;
  }
  return data.published&&data.run?.status==='COMPLETED';
 },{value:id,runs},{timeout});
 await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('批次 已完成'),null,{timeout});
}
