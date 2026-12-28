// 本地 loopback 模型超时桩：接收请求后挂起 120 秒再回 500，不产生任何外发/付费调用。
import http from 'node:http';

const port = Number(process.argv[2] || 8799);
const server = http.createServer((req, res) => {
  req.resume();
  setTimeout(() => {
    try { res.writeHead(500, {'content-type': 'text/plain'}); res.end('simulated model timeout'); } catch {}
  }, 120000);
});
server.listen(port, '127.0.0.1');
setInterval(() => {}, 1 << 30);
