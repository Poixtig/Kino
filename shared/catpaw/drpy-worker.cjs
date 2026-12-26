// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const vm = require('node:vm');
const crypto = require('node:crypto');
const zlib = require('node:zlib');
const rsaPkcs1 = require('./drpy-rsa.cjs');
const { parentPort, workerData } = require('node:worker_threads');
const { MAX_RESULT, validateManifest, validateCall } = require('./drpy-schema.cjs');

const ALLOWED_CIPHERS = new Set([
  'aes-128-cbc',
  'aes-256-cbc',
  'aes-128-ecb',
  'aes-256-ecb',
  'aes-256-gcm',
  'chacha20-poly1305'
]);

const manifest = validateManifest(workerData.manifest);
const storagePath = path.join(workerData.state, 'local.json');

let kvStore = Object.create(null);
try {
  const loaded = JSON.parse(fs.readFileSync(storagePath, 'utf8'));
  if (loaded && typeof loaded === 'object' && !Array.isArray(loaded)) {
    kvStore = loaded;
  }
} catch (_) {}

let reqSeq = 0;
let callDeadline = 0;
let ruleInitialized = false;
let sawEncodingError = false;
let ipcBuffer = new SharedArrayBuffer(MAX_RESULT + 16);
const inflightIds = new Set();

function makeHostBridge(fn) {
  return Object.setPrototypeOf((...args) => {
    try {
      return JSON.stringify({ value: fn(...args) });
    } catch (err) {
      const code = /^drpy_/.test(err.message) ? err.message : 'drpy_host_error';
      return JSON.stringify({ error: code });
    }
  }, null);
}

const sandbox = vm.createContext(Object.create(null), {
  name: 'Kino DRPY',
  codeGeneration: { strings: true, wasm: false },
  microtaskMode: 'afterEvaluate'
});

sandbox.__request = makeHostBridge((url, optsJson, sourceEncoding) => {
  const opts = JSON.parse(optsJson);
  const resolved = new URL(url, manifest.origin);
  if (resolved.protocol === 'pkg:') {
    if (
      String(opts.method || 'GET').toUpperCase() !== 'GET' ||
      !Object.prototype.hasOwnProperty.call(manifest.modules, resolved.href)
    ) {
      sandbox.__drpyUnsupported = 'drpy_local_module_missing';
      throw Error('drpy_local_module_missing');
    }
    const modText = manifest.modules[resolved.href];
    sawEncodingError = false;
    return {
      code: 200,
      content: opts.buffer === 2 ? Buffer.from(modText).toString('base64') : modText,
      headers: {
        'content-type': resolved.pathname.endsWith('.json') ? 'application/json' : 'text/javascript'
      },
      url: resolved.href
    };
  }

  const budget = Math.min(
    Math.max(Number(opts.timeout) || manifest.requestTimeoutMs, 100),
    15000,
    callDeadline - Date.now()
  );
  if (budget <= 0) throw Error('drpy_http_timeout');

  const id = ++reqSeq;
  const buf = ipcBuffer;
  const signal = new Int32Array(buf, 0, 4);
  Atomics.store(signal, 0, 0);
  Atomics.store(signal, 1, 0);

  inflightIds.add(id);
  parentPort.postMessage({
    kind: 'http',
    id,
    url: String(url),
    options: opts,
    sourceEncoding,
    buffer: buf,
    deadline: Math.min(callDeadline, Date.now() + budget)
  });

  const waitOutcome = Atomics.wait(signal, 0, 0, budget);
  inflightIds.delete(id);

  if (waitOutcome === 'timed-out' && Atomics.load(signal, 0) === 0) {
    ipcBuffer = new SharedArrayBuffer(MAX_RESULT + 16);
    parentPort.postMessage({ kind: 'cancel', id });
    throw Error('drpy_http_timeout');
  }

  const byteLen = Atomics.load(signal, 1);
  if (byteLen < 0 || byteLen > MAX_RESULT) throw Error('drpy_http_response');
  const parsed = JSON.parse(Buffer.from(buf, 16, byteLen).toString('utf8'));
  if (Atomics.load(signal, 0) !== 1) {
    if (parsed.error === 'drpy_http_encoding') sawEncodingError = true;
    throw Error(parsed.error || 'drpy_http_response');
  }
  sawEncodingError = false;
  return parsed;
});

sandbox.__local = makeHostBridge((op, ns, key, valJson) => {
  if (typeof ns !== 'string' || ns.length > 256 || typeof key !== 'string' || key.length > 512) {
    throw Error('drpy_storage_key');
  }
  const compositeKey = JSON.stringify([ns, key]);
  if (op === 'get') {
    return Object.prototype.hasOwnProperty.call(kvStore, compositeKey) ? kvStore[compositeKey] : null;
  }
  const nextStore = { ...kvStore };
  if (op === 'delete') delete nextStore[compositeKey];
  else if (op === 'set') nextStore[compositeKey] = JSON.parse(valJson);
  else throw Error('drpy_storage_action');

  const serialized = JSON.stringify(nextStore);
  if (Buffer.byteLength(serialized) > 512 * 1024 || Object.keys(nextStore).length > 2048) {
    throw Error('drpy_storage_limit');
  }
  const tmpFile = storagePath + '.tmp';
  fs.writeFileSync(tmpFile, serialized, { mode: 0o600 });
  fs.renameSync(tmpFile, storagePath);
  kvStore = nextStore;
  return null;
});

sandbox.__join = makeHostBridge((base, rel) => new URL(rel, base || manifest.origin).href);

sandbox.__random = makeHostBridge(len => {
  if (!Number.isInteger(len) || len < 0 || len > 65536) throw Error('drpy_random_size');
  return Array.from(crypto.randomBytes(len));
});

sandbox.__rsaPkcs1 = makeHostBridge(rsaPkcs1);

sandbox.__rsaPubEnc = makeHostBridge((pem, dataB64) => {
  if (typeof pem !== 'string' || pem.length > 8192 || typeof dataB64 !== 'string' || dataB64.length > 8192) {
    throw Error('drpy_crypto_invalid');
  }
  return crypto
    .publicEncrypt({ key: pem, padding: crypto.constants.RSA_PKCS1_PADDING }, Buffer.from(dataB64, 'base64'))
    .toString('base64');
});

sandbox.__zlib = makeHostBridge((mode, inputB64) => {
  if (typeof inputB64 !== 'string' || inputB64.length > MAX_RESULT) throw Error('drpy_crypto_invalid');
  const raw = Buffer.from(inputB64, 'base64');
  const opts = { maxOutputLength: 2 * 1024 * 1024 };
  if (mode === 'inflate') return zlib.inflateSync(raw, opts).toString('base64');
  if (mode === 'inflateRaw') return zlib.inflateRawSync(raw, opts).toString('base64');
  if (mode === 'gunzip') return zlib.gunzipSync(raw, opts).toString('base64');
  throw Error('drpy_crypto_invalid');
});

sandbox.__cipher = makeHostBridge((op, algo, keyB64, ivB64, dataB64, tagB64) => {
  if (!ALLOWED_CIPHERS.has(algo) || typeof dataB64 !== 'string' || dataB64.length > MAX_RESULT) {
    throw Error('drpy_crypto_invalid');
  }
  const key = Buffer.from(String(keyB64 || ''), 'base64');
  const iv = ivB64 ? Buffer.from(String(ivB64), 'base64') : Buffer.alloc(0);
  const data = Buffer.from(dataB64, 'base64');
  const cipherOpts = algo === 'chacha20-poly1305' ? { authTagLength: 16 } : undefined;
  const isAead = algo === 'aes-256-gcm' || algo === 'chacha20-poly1305';
  const ivArg = algo.endsWith('-ecb') ? null : iv;

  if (op === 'encrypt') {
    const enc = crypto.createCipheriv(algo, key, ivArg, cipherOpts);
    const out = Buffer.concat([enc.update(data), enc.final()]);
    return { data: out.toString('base64'), tag: isAead ? enc.getAuthTag().toString('base64') : '' };
  }
  if (op === 'decrypt') {
    const dec = crypto.createDecipheriv(algo, key, ivArg, cipherOpts);
    if (isAead) dec.setAuthTag(Buffer.from(String(tagB64 || ''), 'base64'));
    const out = Buffer.concat([dec.update(data), dec.final()]);
    return { data: out.toString('base64') };
  }
  throw Error('drpy_crypto_invalid');
});

const VM_BOOTSTRAP = `
globalThis.window = globalThis;
globalThis.self = globalThis;
globalThis.navigator = { appName: 'Netscape' };
globalThis.console = { log() {}, warn() {}, error() {} };
globalThis.print = globalThis.log = function () {};
function bridgeValue(raw) {
  const parsed = JSON.parse(raw);
  if (parsed.error) throw new Error(parsed.error);
  return parsed.value;
}
globalThis.crypto = {
  getRandomValues(view) {
    const bytes = bridgeValue(__random(view.byteLength));
    new Uint8Array(view.buffer, view.byteOffset, view.byteLength).set(bytes);
    return view;
  }
};
globalThis.rsaPkcs1 = (op, key, input) => {
  try { return bridgeValue(__rsaPkcs1(op, key, input)); }
  catch (_) { unsupportedFeature('drpy_crypto_invalid'); }
};
globalThis.rsaPublicEncrypt = (pem, dataB64) => {
  try { return bridgeValue(__rsaPubEnc(String(pem || ''), String(dataB64 || ''))); }
  catch (_) { unsupportedFeature('drpy_crypto_invalid'); }
};
globalThis.zlibInflate = (mode, inputB64) => {
  try { return bridgeValue(__zlib(String(mode || ''), String(inputB64 || ''))); }
  catch (_) { unsupportedFeature('drpy_crypto_invalid'); }
};
globalThis.nodeCipher = (op, algo, keyB64, ivB64, dataB64, tagB64) => {
  try { return bridgeValue(__cipher(String(op || ''), String(algo || ''), String(keyB64 || ''), String(ivB64 || ''), String(dataB64 || ''), String(tagB64 || ''))); }
  catch (_) { unsupportedFeature('drpy_crypto_invalid'); }
};
globalThis.req = (url, options = {}) => {
  const enc = typeof rule === 'object' && rule ? (rule.encoding || rule.编码) : '';
  return bridgeValue(__request(String(url), JSON.stringify(options), typeof enc === 'string' ? enc : ''));
};
globalThis.__drpyOrigin = ${JSON.stringify(manifest.origin)};
globalThis.joinUrl = (base, part) => bridgeValue(__join(String(base || ''), String(part || '')));
globalThis.local = {
  get: (ns, key) => bridgeValue(__local('get', String(ns), String(key), '')),
  set: (ns, key, val) => bridgeValue(__local('set', String(ns), String(key), JSON.stringify(val))),
  delete: (ns, key) => bridgeValue(__local('delete', String(ns), String(key), ''))
};
function unsupportedFeature(code) {
  globalThis.__drpyUnsupported = code;
  throw new Error(code);
}
globalThis.getProxy = () => globalThis.__drpyProxy;
`;

const VM_SELECTORS = `
function queryDom(html, chain) {
  const $ = DRPYDeps.cheerio.load(String(html));
  let cur = $.root();
  for (const step of chain) {
    if (!step) continue;
    const excludes = step.split('--');
    const sel = excludes.shift().trim();
    if (sel && sel !== '*') cur = cur.find(sel);
    if (excludes.length) {
      cur = cur.clone();
      for (const ex of excludes) cur.find(ex).remove();
    }
  }
  return { $, cur };
}
globalThis.pdfa = (html, expr) => {
  const { $, cur } = queryDom(html, String(expr).split('&&'));
  return cur.toArray().map(el => $.html(el));
};
globalThis.pdfl = pdfa;
globalThis.pdfh = (html, expr) => {
  const steps = String(expr).split('&&');
  const attr = steps.pop();
  const { cur } = queryDom(html, steps);
  const first = cur.first();
  if (attr === 'Text') return first.text().trim();
  if (attr === 'Html') return first.html() || '';
  return first.attr(attr) || '';
};
globalThis.pd = (html, expr, base) => {
  const val = pdfh(html, expr);
  return val ? joinUrl(base, val) : '';
};
`;

function evalInSandbox(source, filename, timeoutMs = 5000) {
  return new vm.Script(source, { filename }).runInContext(sandbox, {
    timeout: timeoutMs,
    microtaskMode: 'afterEvaluate'
  });
}

function abortInflightHttp() {
  for (const id of inflightIds) {
    parentPort.postMessage({ kind: 'cancel', id });
  }
  inflightIds.clear();
}

function sendJson(res, status, body) {
  if (res.destroyed || res.writableEnded) return;
  try {
    if (!res.headersSent) {
      res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    }
    res.end(JSON.stringify(body));
  } catch (_) {
    try { res.destroy(); } catch (_) {}
  }
}

(async () => {
  evalInSandbox(VM_BOOTSTRAP, 'drpy-host-bootstrap');
  evalInSandbox(fs.readFileSync(path.join(__dirname, 'drpy-dependencies.js'), 'utf8'), 'drpy-dependencies');
  evalInSandbox(VM_SELECTORS, 'drpy-host-selectors');
  evalInSandbox(fs.readFileSync(path.join(__dirname, 'drpy-core.js'), 'utf8'), 'drpy-core');

  function invokeSpider(req, res, call, isProxy = false) {
    callDeadline = Date.now() + 20000;
    parentPort.postMessage({ kind: 'call-start', deadline: callDeadline });
    try {
      sandbox.__drpyUnsupported = null;
      sawEncodingError = false;

      if (!ruleInitialized) {
        const initScript =
          '__drpy.init((function(){\n' +
          manifest.rule +
          '\n;if(typeof rule!=="object"||rule===null)throw new Error("drpy_rule_missing");return rule;})());';
        evalInSandbox(initScript, 'drpy-source-init', Math.max(1, callDeadline - Date.now()));
        if (sandbox.__drpyUnsupported) throw Error(sandbox.__drpyUnsupported);
        ruleInitialized = true;
      }

      const callScript =
        '(()=>{const args=JSON.parse(' +
        JSON.stringify(JSON.stringify(call.args)) +
        ');const out=__drpy[' +
        JSON.stringify(call.method) +
        '](...args);if(out&&typeof out.then==="function")throw new Error("drpy_async_result");return typeof out==="string"?out:JSON.stringify(out);})()';
      const rawOut = evalInSandbox(callScript, 'drpy-source-' + call.method, Math.max(1, callDeadline - Date.now()));
      if (sandbox.__drpyUnsupported) throw Error(sandbox.__drpyUnsupported);
      if (typeof rawOut !== 'string' || Buffer.byteLength(rawOut) > MAX_RESULT) {
        throw Error('drpy_result');
      }

      const parsedOut = JSON.parse(rawOut);
      if (isProxy) {
        if (
          !Array.isArray(parsedOut) ||
          parsedOut.length !== 3 ||
          !Number.isInteger(parsedOut[0]) ||
          parsedOut[0] < 200 ||
          parsedOut[0] > 599 ||
          typeof parsedOut[1] !== 'string' ||
          parsedOut[1].length > 256 ||
          /[\r\n\0]/.test(parsedOut[1])
        ) {
          throw Error('drpy_proxy_result');
        }
        const bodyData = parsedOut[2];
        if (
          typeof bodyData !== 'string' &&
          !(Array.isArray(bodyData) && bodyData.every(b => Number.isInteger(b) && b >= 0 && b <= 255))
        ) {
          throw Error('drpy_proxy_result');
        }
        let payload = Buffer.from(bodyData);
        let status = parsedOut[0];
        if (payload.length > MAX_RESULT) throw Error('drpy_proxy_result');

        const isText = /^text\/|json|mpegurl/i.test(parsedOut[1]);
        const respHeaders = {
          'Content-Type': parsedOut[1],
          'Cache-Control': 'no-store',
          'Accept-Ranges': isText ? 'none' : 'bytes'
        };

        if (req.headers.range && status === 200 && !isText) {
          const match = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range);
          let start = 0;
          let end = payload.length - 1;
          if (match && match[1]) {
            start = Number(match[1]);
            if (match[2]) end = Math.min(end, Number(match[2]));
          } else if (match && match[2]) {
            start = Math.max(0, payload.length - Number(match[2]));
          }
          if (
            !match ||
            (!match[1] && !match[2]) ||
            !Number.isSafeInteger(start) ||
            !Number.isSafeInteger(end) ||
            start > end ||
            start >= payload.length
          ) {
            res.writeHead(416, { 'Content-Range': 'bytes */' + payload.length });
            return res.end();
          }
          respHeaders['Content-Range'] = 'bytes ' + start + '-' + end + '/' + payload.length;
          payload = payload.subarray(start, end + 1);
          status = 206;
        }

        respHeaders['Content-Length'] = payload.length;
        res.writeHead(status, respHeaders);
        res.end(req.method === 'HEAD' ? undefined : payload);
      } else {
        if (!parsedOut || typeof parsedOut !== 'object' || Array.isArray(parsedOut)) {
          throw Error('drpy_result');
        }
        if (call.method === 'category' && Array.isArray(parsedOut.list) && parsedOut.list.length === 1) {
          const only = parsedOut.list[0];
          if (
            only &&
            only.vod_id === 'no_data' &&
            only.vod_name === '无数据,防无限请求' &&
            only.vod_remarks === '不要点,会崩的' &&
            only.vod_pic === '' &&
            parsedOut.total === 1 &&
            parsedOut.pagecount === 1 &&
            parsedOut.limit === 1
          ) {
            if (sawEncodingError) throw Error('drpy_http_encoding');
            parsedOut.list = [];
            parsedOut.total = 0;
          }
        }
        if (call.method === 'play' && rawOut.includes(sandbox.__drpyProxy)) {
          parentPort.postMessage({ kind: 'playback' });
        }
        sendJson(res, 200, parsedOut);
      }
    } catch (err) {
      const reason = sandbox.__drpyUnsupported || err.message;
      const errCode = /^drpy_[a-z_]+$/.test(reason)
        ? reason
        : err.code === 'ERR_SCRIPT_EXECUTION_TIMEOUT'
          ? 'drpy_execution_timeout'
          : 'drpy_source_failed';
      sendJson(res, 422, { error: errCode });
    } finally {
      abortInflightHttp();
      callDeadline = 0;
      parentPort.postMessage({ kind: 'call-end' });
    }
  }

  const server = http.createServer((req, res) => {
    req.on('error', () => {});
    res.on('error', () => {});
    if (!req.url || req.url.length > 8192) return sendJson(res, 414, { error: 'drpy_route' });
    let parsedUrl;
    try {
      parsedUrl = new URL(req.url, 'http://127.0.0.1');
    } catch (_) {
      return sendJson(res, 400, { error: 'drpy_route' });
    }
    if (parsedUrl.pathname === '/proxy' && (req.method === 'GET' || req.method === 'HEAD')) {
      return invokeSpider(req, res, { method: 'proxy', args: [Object.fromEntries(parsedUrl.searchParams)] }, true);
    }
    if (req.method !== 'POST' || req.url !== '/api/drpy') {
      return sendJson(res, 404, { error: 'drpy_route' });
    }
    let size = 0;
    const bodyChunks = [];
    req.on('data', chunk => {
      size += chunk.length;
      if (size > MAX_RESULT) {
        req.destroy();
        return;
      }
      bodyChunks.push(chunk);
    });
    req.on('end', () => {
      if (res.destroyed) return;
      let call;
      try {
        call = validateCall(JSON.parse(Buffer.concat(bodyChunks).toString('utf8')));
      } catch (_) {
        return sendJson(res, 400, { error: 'drpy_call' });
      }
      invokeSpider(req, res, call);
    });
  });

  server.on('error', () => {});
  server.requestTimeout = 25000;
  server.headersTimeout = 5000;
  server.listen(0, '127.0.0.1', () => {
    const port = server.address().port;
    sandbox.__drpyProxy = 'http://127.0.0.1:' + port + '/proxy?do=js';
    parentPort.postMessage({ kind: 'ready', port });
  });
})().catch(() => parentPort.postMessage({ kind: 'fatal', code: 'drpy_start_failed' }));
