import {execFileSync} from 'node:child_process';
import {mkdirSync} from 'node:fs';
const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8'}).trim();
function v3(){
const app=JSON.parse(docker('inspect','audit-v3-web'))[0];
const db=JSON.parse(docker('inspect','audit-v3-pg'))[0];
const network='audit-v3-net';
if(!app.State.Running || !db.State.Running ||
 !app.NetworkSettings.Networks[network] || !db.NetworkSettings.Networks[network] ||
 app.NetworkSettings.Ports['8086/tcp']?.[0]?.HostPort!=='8089' ||
 app.NetworkSettings.Ports['8086/tcp'][0].HostIp!=='127.0.0.1' ||
 !app.Config.Env.includes('DATABASE_URL=jdbc:postgresql://audit-v3-pg:5432/audit_v3') ||
 !app.Config.Env.includes('DEEPSEEK_API_KEY=') ||
 docker('exec','audit-v3-pg','psql','-U','freight','-d','audit_v3','-Atc','select current_database()')!=='audit_v3')
 throw Error('验收实例身份不符，停止写入');
const base='http://127.0.0.1:8089';
if(process.env.AUDIT_URL && process.env.AUDIT_URL!==base)throw Error('禁止使用其他实例');
const task=process.env.AUDIT_TASK;
if(!/^V3-M[0-6]-\d\d$/.test(task))throw Error('缺少验收编号');
const output='reports/v3/'+task.slice(3,5)+'/'+task+'/'+Date.now();
mkdirSync(output,{recursive:true});
console.log(output);
return {base,output};
}
const target=['S02-A','S02-B','S02-C','S02-D','S03-D','S04'].includes(process.env.AUDIT_TASK)||process.env.AUDIT_TASK?.startsWith('R4-')?await import('./r4-isolated.mjs'):v3();
export const base=target.base,output=target.output;
