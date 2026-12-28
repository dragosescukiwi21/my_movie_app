// One route for both: browsers get a page, the TV app (which asks for video/*) gets the file.
//   node server.js "D:/Movies"
// Files are matched by TMDB id at the start of the name: "786892 Furiosa.mkv", "786892.mp4".
const http = require('http'), fs = require('fs'), path = require('path');
const dir = path.resolve(process.argv[2] || '.'), port = process.env.PORT || 8090;
const TYPES = { '.mp4': 'video/mp4', '.m4v': 'video/mp4', '.mkv': 'video/x-matroska', '.webm': 'video/webm', '.ts': 'video/mp2t' };

const find = (id) => fs.readdirSync(dir).find((f) => TYPES[path.extname(f).toLowerCase()] && f.match(/^\d+/)?.[0] === id);

http.createServer((req, res) => {
  const id = /^\/movies?\/(\d+)$/.exec(new URL(req.url, 'http://x').pathname)?.[1];
  const name = id && find(id);
  if (!name) { res.writeHead(404); return res.end('Not found'); }
  const wantsPage = (req.headers.accept || '').includes('text/html');
  if (wantsPage) {
    res.writeHead(200, { 'content-type': 'text/html', vary: 'accept' });
    return res.end(`<!doctype html><body style="margin:0;background:#000"><video src="/movies/${id}" controls autoplay style="width:100vw;height:100vh"></video>`);
  }
  const file = path.join(dir, name), size = fs.statSync(file).size;
  const m = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
  let start = 0, end = size - 1;
  if (m && (m[1] || m[2])) {
    start = m[1] ? +m[1] : Math.max(0, size - +m[2]);
    end = m[1] && m[2] ? Math.min(+m[2], end) : end;
    if (start > end) { res.writeHead(416, { 'content-range': `bytes */${size}` }); return res.end(); }
  }
  // Range support is what makes skipping and resuming work.
  res.writeHead(m ? 206 : 200, {
    'content-type': TYPES[path.extname(name).toLowerCase()], 'content-length': end - start + 1, 'accept-ranges': 'bytes', vary: 'accept',
    ...(m && { 'content-range': `bytes ${start}-${end}/${size}` }),
  });
  if (req.method === 'HEAD') return res.end();
  const stream = fs.createReadStream(file, { start, end });
  stream.on('error', () => res.destroy());
  res.on('close', () => stream.destroy());
  stream.pipe(res);
}).listen(port, () => console.log(`Serving ${dir} on port ${port}`));
