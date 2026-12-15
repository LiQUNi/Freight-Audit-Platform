// Read-only account quota query. Never reads or prints credential files.
import {spawn,execFileSync} from 'node:child_process';
import {writeFileSync} from 'node:fs';
const executable=execFileSync('powershell',['-NoProfile','-Command','(Get-Command codex).Source'],{encoding:'utf8'}).trim();
const server=spawn(executable,['app-server','--stdio'],{stdio:['pipe','pipe','ignore'],windowsHide:true});
let buffer='',done=false;
const timer=setTimeout(()=>finish({status:'UNAVAILABLE',reason:'account/rateLimits/read timed out'}),25000);
function send(message){server.stdin.write(JSON.stringify(message)+'\n')}
function finish(result){
 if(done)return;done=true;clearTimeout(timer);
 writeFileSync('reports/r4/RESUME-20261215/account-quota.json',JSON.stringify({checkedAt:new Date().toISOString(),...result},null,2));
 console.log(JSON.stringify(result));server.kill();
}
server.on('error',()=>finish({status:'UNAVAILABLE',reason:'app-server launch failed'}));
server.on('exit',()=>{if(!done)finish({status:'UNAVAILABLE',reason:'app-server exited before quota response'})});
server.stdout.on('data',chunk=>{
 buffer+=chunk;
 for(;;){
  const newline=buffer.indexOf('\n');if(newline<0)break;
  const line=buffer.slice(0,newline);buffer=buffer.slice(newline+1);
  let message;try{message=JSON.parse(line)}catch{continue}
  if(message.id===1){
   if(message.error){finish({status:'UNAVAILABLE',reason:'initialize rejected'});return}
   send({method:'initialized',params:{}});
   send({id:2,method:'account/rateLimits/read',params:{}});
  }
  if(message.id===2){
   if(message.error){finish({status:'UNAVAILABLE',reason:'account/rateLimits/read rejected'});return}
   const windows=[];
   function walk(value,path=''){
    if(!value||typeof value!=='object')return;
    if(typeof value.usedPercent==='number')windows.push({path,usedPercent:value.usedPercent,windowDurationMins:value.windowDurationMins,resetsAt:value.resetsAt});
    for(const [key,child] of Object.entries(value))if(child&&typeof child==='object')walk(child,path?path+'.'+key:key);
   }
   walk(message.result);
   const weekly=windows.filter(x=>x.windowDurationMins===10080);
   finish({status:weekly.length?'AVAILABLE':'NO_WEEKLY_WINDOW',windows,stopAtRemainingPercent:15,
    thresholdReached:weekly.some(x=>100-x.usedPercent<=15)});
  }
 }
});
send({id:1,method:'initialize',params:{clientInfo:{name:'freight_audit_quota_check',version:'1.0.0'},capabilities:{experimentalApi:true}}});

