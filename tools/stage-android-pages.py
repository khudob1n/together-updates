#!/usr/bin/env python3
"""Stage a signed APK with a public manifest and keep every Pages asset below 25 MiB."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

p = argparse.ArgumentParser()
p.add_argument('apk', type=Path)
p.add_argument('directory', type=Path)
p.add_argument('version')
p.add_argument('code', type=int)
p.add_argument('--keep', type=Path, action='append', default=[])
p.add_argument('--part-size-mib', type=int, choices=range(1, 21), default=20)
args = p.parse_args()
assert re.fullmatch(r'\d+\.\d+\.\d+', args.version)
assert args.code > 0
apk_name = f'together-{args.version}.apk'
origin = 'https://together-mobile-android.pages.dev'
out = args.directory
out.mkdir(parents=True, exist_ok=False)
data = args.apk.read_bytes()
assert 0 < len(data) <= 96 * 1024 * 1024
names = set()
parts = {}
headers = ['/update.json\n  Cache-Control: no-store\n  Content-Type: application/json; charset=utf-8\n']

def stage(source, name, part_size=20 * 1024 * 1024):
    assert re.fullmatch(r'together-\d+\.\d+\.\d+\.apk', name) and name not in names
    names.add(name)
    size = source.stat().st_size
    assert 0 < size <= 96 * 1024 * 1024
    headers.append(f'/{name}\n  Content-Type: application/vnd.android.package-archive\n  Content-Disposition: attachment\n')
    if size <= 25 * 1024 * 1024:
        shutil.copyfile(source, out / name)
        return
    paths = []
    with source.open('rb') as file:
        for i, block in enumerate(iter(lambda: file.read(part_size), b'')):
            piece = f'{name}.part{i:02d}.bin'
            (out / piece).write_bytes(block)
            paths.append('/' + piece)
    parts['/' + name] = {'size': size, 'pieces': paths}

stage(args.apk, apk_name, args.part_size_mib * 1024 * 1024)
for apk in args.keep:
    stage(apk, apk.name)
(out / 'update.json').write_text(json.dumps({
    'versionCode': args.code,
    'apkUrl': f'{origin}/{apk_name}',
    'sha256': hashlib.sha256(data).hexdigest(),
}, indent=2) + '\n')
(out / '_headers').write_text(''.join(headers))
if parts:
    (out / '_routes.json').write_text(json.dumps({'version': 1, 'include': list(parts), 'exclude': []}))
    (out / '_worker.js').write_text('const apks = new Map(' + json.dumps(list(parts.items())) + ');\n' + '''
export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const file = apks.get(url.pathname);
    if (!file) return env.ASSETS.fetch(request);
    const {size, pieces} = file;
    if (!["GET", "HEAD"].includes(request.method)) return new Response(null, {status: 405, headers: {Allow: "GET, HEAD"}});
    const headers = {
      "Content-Type": "application/vnd.android.package-archive",
      "Content-Disposition": 'attachment; filename="' + url.pathname.slice(1) + '"',
      "Content-Length": String(size),
      "Cache-Control": "public, max-age=86400, immutable",
    };
    if (request.method === "HEAD") return new Response(null, {headers});
    const {readable, writable} = new FixedLengthStream(size);
    const copy = async () => {
      try {
        for (const piece of pieces) {
          const part = await env.ASSETS.fetch(new Request(new URL(piece, url)));
          if (!part.ok || !part.body) throw new Error("Missing APK part");
          await part.body.pipeTo(writable, {preventClose: true, preventAbort: true});
        }
        await writable.close();
      } catch (error) {
        await writable.abort(error);
      }
    };
    ctx.waitUntil(copy());
    return new Response(readable, {headers});
  },
};
''')
