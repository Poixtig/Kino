// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const { Worker, isMainThread, parentPort, workerData } = require('node:worker_threads');

const SHA256_RE = /^[a-f0-9]{64}$/;

if (!isMainThread) {
  if (typeof WebAssembly === 'undefined') {
    for (const sym of ['Headers', 'Request', 'Response', 'FormData', 'Blob', 'File', 'fetch']) {
      delete globalThis[sym];
    }
    const pureFetch = require('./fetch.cjs');
    for (const sym of ['Headers', 'Request', 'Response', 'FormData', 'Blob', 'File']) {
      Object.defineProperty(globalThis, sym, { configurable: true, writable: true, value: pureFetch[sym] });
    }
    Object.defineProperty(globalThis, 'fetch', { configurable: true, writable: true, value: pureFetch.default });
  }

  const net = require('node:net');
  require('node:os').networkInterfaces = () => ({
    lo: [{
      address: '127.0.0.1',
      netmask: '255.0.0.0',
      family: 'IPv4',
      mac: '00:00:00:00:00:00',
      internal: true,
      cidr: '127.0.0.1/8'
    }]
  });

  const origListen = net.Server.prototype.listen;
  net.Server.prototype.listen = function (...args) {
    const cb = args.find(arg => typeof arg === 'function');
    return origListen.call(this, { host: '127.0.0.1', port: 0 }, cb);
  };

  process.env.NODE_PATH = workerData.state;
  let primaryServer = null;
  global.catServerFactory = handler => (primaryServer = http.createServer(handler));
  global.catDartServerPort = () => 0;
  global.messageToDart = async () => null;

  (async () => {
    const bundle = require(workerData.script);
    if (typeof bundle.start !== 'function') throw Error('entry');
    let config = {};
    const configPath = path.join(path.dirname(workerData.script), 'index.config.cjs');
    if (fs.existsSync(configPath)) {
      try {
        const mod = require(configPath);
        if (mod && typeof mod === 'object') {
          config = (mod.default && typeof mod.default === 'object') ? mod.default : mod;
        }
      } catch (_) {}
    }
    await bundle.start(config);
    if (primaryServer && !primaryServer.listening) {
      await new Promise((resolve, reject) => {
        primaryServer.once('listening', resolve);
        primaryServer.once('error', reject);
      });
    }
    const addr = primaryServer?.address();
    if (!addr || addr.address !== '127.0.0.1') throw Error('listen');
    primaryServer.on('error', () => {});
    parentPort.postMessage({ port: addr.port });
  })().catch(() => {
    parentPort.postMessage({ error: 'bundle_start_failed' });
  });
} else {
  const net = require('node:net');
  const embedded = process.argv.includes('--embedded');

  process.on('uncaughtException', err => {
    try {
      process.stderr.write('[catpaw-host] uncaughtException: ' + (err && err.message ? err.message : String(err)) + '\n');
    } catch (_) {}
  });
  process.on('unhandledRejection', reason => {
    try {
      process.stderr.write('[catpaw-host] unhandledRejection: ' + (reason && reason.message ? reason.message : String(reason)) + '\n');
    } catch (_) {}
  });

  const MAX_RUNTIMES = 6;
  const OPTIONAL_EXT_ADAPTERS = new Set([
    'jpys-v1', 'jpj-v1', 'nmyswv-v1', 'hmys-v1', 'app99-v1', 'appsx-v1', 'newcz-v1', 'libvio-v1',
    'ygp-v1', 'kanqiu-v1', 'doubao-v1', 'livegz-v1', 'alllive-v1', 'tingshu275-v1', 'yueting-v1',
    'seedhub-v1', 'szps-v1', 'ypanso-v1', 'bpanso-v1', 'kkss-v1', 'uuss-v1', 'jumitv-v1',
    'wexappv7-v1', 'wexguazi-v1', 'wexduboku-v1', 'wexwencai-v1', 'wexfengye-v1', 'wexjianpian-v1',
    'wexjuxiafan-v1', 'wexrebo-v1', 'wexbobo-v1', 'wexikanbot-v1', 'wexyiys-v1', 'wexhanxiaoquan-v1',
    'wexduoduo-v1', 'wexhuban-v1', 'wexkuaiying-v1', 'wexlabi-v1', 'wexmuou-v1', 'wexshandian-v1',
    'wexxiaopan-v1', 'wexzhizhen-v1', 'wexwogg-v1', 'wexhuajuan-v1', 'wexjutou-v1', 'wexzhinan-v1',
    'wexwoniu-v1', 'wexpianku-v1', 'wexqiwei-v1', 'wexyidong-v1', 'wexaipanso-v1', 'wexhaiyin-v1',
    'wexquanpan-v1', 'wexkaka-v1', 'wexmodu-v1', 'wexhaokan-v1', 'wexqimiao-v1', 'wexkuwoa-v1',
    'wexqingting-v1', 'wexsportguazi-v1', 'wexkafei-v1', 'wexkanqiutong-v1', 'wexkanqiu-v1', 'wexwwe-v1'
  ]);
  const CORE_ADAPTERS = new Set(['dm84-v1', 'auete-v1', 'bttwoo-v1', 'appgz-v1', 't4-v1', 'apptt-v1', 'fy-v1']);
  const REQUIRED_EXT_ADAPTERS = new Set(['t4-v1', 'apptt-v1']);
  const BOOTSTRAP_CODES = new Set([
    'guard_artifact_unsupported', 'guard_artifact_integrity', 'guard_artifact_invalid',
    'bootstrap_timeout', 'bootstrap_request'
  ]);
  const SKIP_T4_KEYS = new Set(['nodejs_baseset', 'nodejs_gengxin', 'nodejs_mypan']);

  const rootDir = path.resolve(process.argv[2]);
  const readyFile = path.resolve(process.argv[3]);
  const rebindFile = path.join(rootDir, 'rebind.json');
  const authSecret = crypto.randomBytes(32).toString('hex');

  const activeRuntimes = new Map();
  const pendingLoads = new Map();
  const releaseEpochs = new Map();
  let creationChain = Promise.resolve();
  let rebindChain = Promise.resolve();
  let activeBootstrap = null;
  let warmBootstrapWorker = null;
  let httpServer = null;
  let readySeqCounter = 0;
  let lastRebindSeq = 0;
  let shuttingDown = false;
  let resetting = false;

  fs.mkdirSync(rootDir, { recursive: true, mode: 0o700 });
  try { fs.unlinkSync(rebindFile); } catch (_) {}

  async function terminateWarmBootstrap() {
    const w = warmBootstrapWorker;
    warmBootstrapWorker = null;
    if (w) {
      try { await w.terminate(); } catch (_) {}
    }
  }

  function sendJson(res, status, payload) {
    if (res.destroyed || res.writableEnded) return;
    try {
      if (!res.headersSent) {
        res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
      }
      res.end(JSON.stringify(payload));
    } catch (_) {
      try { res.destroy(); } catch (_) {}
    }
  }

  async function handlePortBootstrap(req, res) {
    if (resetting || shuttingDown) {
      req.resume();
      return sendJson(res, 409, { error: 'runtime_reset' });
    }
    if (activeBootstrap) {
      req.resume();
      return sendJson(res, 429, { error: 'bootstrap_busy' });
    }

    let markDone;
    const task = {
      worker: null,
      cancel: null,
      done: new Promise(resolve => { markDone = resolve; })
    };
    activeBootstrap = task;
    const onClientClose = () => { task.cancel?.(); };
    res.once('close', onClientClose);

    let status = 200;
    let reply = null;
    try {
      const body = await new Promise((resolve, reject) => {
        const chunks = [];
        let bytes = 0;
        let settled = false;
        const finish = (err, val) => {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          req.off('data', onData);
          req.off('end', onEnd);
          req.off('error', onErr);
          task.cancel = null;
          if (err) reject(err);
          else resolve(val);
        };
        const onData = chunk => {
          bytes += chunk.length;
          if (bytes > 17 * 1024) {
            req.resume();
            finish(Error('bootstrap_request'));
          } else {
            chunks.push(chunk);
          }
        };
        const onEnd = () => {
          try {
            finish(null, JSON.parse(Buffer.concat(chunks).toString('utf8')));
          } catch (_) {
            finish(Error('bootstrap_request'));
          }
        };
        const onErr = () => finish(Error('bootstrap_cancelled'));
        const timer = setTimeout(() => {
          req.resume();
          finish(Error('bootstrap_timeout'));
        }, 2000);
        task.cancel = onErr;
        req.on('data', onData);
        req.once('end', onEnd);
        req.once('error', onErr);
      });

      const needsExt = REQUIRED_EXT_ADAPTERS.has(body?.adapter);
      const optExt = OPTIONAL_EXT_ADAPTERS.has(body?.adapter);
      const sortedKeys = body && !Array.isArray(body) ? Object.keys(body).sort().join(',') : '';
      const keysOk = needsExt
        ? sortedKeys === 'adapter,artifactHash,extension,version'
        : optExt
          ? (sortedKeys === 'adapter,artifactHash,version' || sortedKeys === 'adapter,artifactHash,extension,version')
          : sortedKeys === 'adapter,artifactHash,version';

      if (
        !keysOk ||
        body.version !== 1 ||
        (!optExt && !CORE_ADAPTERS.has(body.adapter)) ||
        typeof body.artifactHash !== 'string' ||
        !SHA256_RE.test(body.artifactHash) ||
        (needsExt && (typeof body.extension !== 'string' || !body.extension.trim() || Buffer.byteLength(body.extension) > 16 * 1024)) ||
        (optExt && Object.prototype.hasOwnProperty.call(body, 'extension') &&
          (typeof body.extension !== 'string' || Buffer.byteLength(body.extension) > 16 * 1024))
      ) {
        throw Error('bootstrap_request');
      }
      if (res.destroyed || shuttingDown || resetting) throw Error('bootstrap_cancelled');

      const importsDir = path.join(rootDir, 'imports');
      try {
        const st = fs.lstatSync(importsDir);
        if (st.isSymbolicLink() || !st.isDirectory()) throw Error();
      } catch (_) {
        throw Error('guard_artifact_invalid');
      }

      const job = {
        file: path.join(importsDir, body.artifactHash + '.jar'),
        hash: body.artifactHash,
        adapter: body.adapter,
        extension: body.extension,
        reusable: true
      };

      let worker = warmBootstrapWorker;
      const isReused = Boolean(worker);
      warmBootstrapWorker = null;
      if (!worker) {
        worker = new Worker(path.join(__dirname, 'drpy-bootstrap-worker.cjs'), {
          workerData: job,
          resourceLimits: { maxOldGenerationSizeMb: 96, maxYoungGenerationSizeMb: 16, stackSizeMb: 2 },
          stdout: true,
          stderr: true
        });
        worker.stdout.resume();
        worker.stderr.resume();
      }
      task.worker = worker;

      const out = await new Promise((resolve, reject) => {
        let settled = false;
        const detach = () => {
          worker.off('message', onMsg);
          worker.off('error', onFail);
          worker.off('exit', onFail);
        };
        const finish = (err, val) => {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          task.cancel = null;
          detach();
          if (err) reject(err);
          else resolve(val);
        };
        const onMsg = val => finish(null, val);
        const onFail = () => finish(Error('guard_artifact_invalid'));
        const timer = setTimeout(() => finish(Error('bootstrap_timeout')), 3800);
        task.cancel = () => finish(Error('bootstrap_cancelled'));
        worker.once('message', onMsg);
        worker.once('error', onFail);
        worker.once('exit', onFail);
        if (isReused) worker.postMessage(job);
      });

      let retainWorker = false;
      if (out && out.reusable && !shuttingDown && !resetting) {
        retainWorker = true;
        delete out.reusable;
      }
      if (out.error) throw Error(out.error);
      reply = out;
      if (retainWorker && task.worker === worker) {
        worker.once('exit', () => { if (warmBootstrapWorker === worker) warmBootstrapWorker = null; });
        worker.once('error', () => { if (warmBootstrapWorker === worker) warmBootstrapWorker = null; });
        warmBootstrapWorker = worker;
        task.worker = null;
      }
    } catch (err) {
      const code = BOOTSTRAP_CODES.has(err.message) ? err.message : 'guard_artifact_invalid';
      status = code === 'bootstrap_request' ? 400 : code === 'bootstrap_timeout' ? 504 : 422;
      reply = { error: code };
    } finally {
      res.off('close', onClientClose);
      try { await task.worker?.terminate(); } catch (_) {}
      if (activeBootstrap === task) activeBootstrap = null;
      markDone();
    }

    if (!res.destroyed && !shuttingDown && reply) {
      sendJson(res, status, reply);
    }
  }

  async function stopInstance(inst) {
    try { inst.http?.close(); } catch (_) {}
    clearTimeout(inst.callTimer);
    try { inst.manager?.close(); } catch (_) {}
    try { await inst.worker.terminate(); } catch (_) {}
  }

  function loadRuntime(hash) {
    if (resetting || shuttingDown) return Promise.reject(Error('runtime_reset'));
    if (activeRuntimes.has(hash)) return activeRuntimes.get(hash).ready;
    if (pendingLoads.has(hash)) return pendingLoads.get(hash);

    const epoch = releaseEpochs.get(hash) || 0;
    const deadline = Date.now() + 20000;
    const created = creationChain.then(() => spawnRuntime(hash, epoch, deadline));
    creationChain = created.then(() => {}, () => {});
    const readyPromise = created.then(inst => inst.ready).finally(() => pendingLoads.delete(hash));
    pendingLoads.set(hash, readyPromise);
    return readyPromise;
  }

  async function spawnRuntime(hash, epoch, deadline) {
    if (!SHA256_RE.test(hash)) throw Error('bundle_id');
    if ((releaseEpochs.get(hash) || 0) !== epoch || shuttingDown || resetting) throw Error('bundle_released');
    if (activeRuntimes.has(hash)) return activeRuntimes.get(hash);

    while (activeRuntimes.size >= MAX_RUNTIMES) {
      const now = Date.now();
      const recentPlayed = new Set(
        Array.from(activeRuntimes.entries())
          .filter(([, r]) => r.played > 0 && now - r.played <= 15 * 60 * 1000)
          .sort((a, b) => b[1].played - a[1].played)
          .slice(0, 2)
          .map(([k]) => k)
      );
      const victim = Array.from(activeRuntimes.entries())
        .filter(([k, r]) => r.port && !r.active && !r.manager && !recentPlayed.has(k))
        .sort((a, b) => a[1].used - b[1].used)[0];

      if (!victim) {
        if (shuttingDown || resetting || Date.now() >= deadline || (releaseEpochs.get(hash) || 0) !== epoch) {
          throw Error('runtime_limit');
        }
        if (!Array.from(activeRuntimes.values()).some(r => r.kind === 'drpy' || !r.port)) {
          throw Error('runtime_limit');
        }
        await new Promise(resolve => setTimeout(resolve, 20));
        continue;
      }
      activeRuntimes.delete(victim[0]);
      await stopInstance(victim[1]);
    }

    if (Date.now() >= deadline) throw Error('runtime_queue_timeout');

    const bundleDir = path.join(rootDir, hash);
    let entryFile = path.join(bundleDir, 'index.cjs');
    const drpyFile = path.join(bundleDir, 'drpy.json');
    const kind = fs.existsSync(entryFile) ? 'catpaw' : 'drpy';
    if (kind === 'catpaw' && fs.existsSync(drpyFile)) throw Error('bundle_ambiguous');
    if (kind === 'drpy') entryFile = drpyFile;

    let stateDir = path.join(bundleDir, 'state');
    const stat = fs.statSync(entryFile);
    if (!stat.isFile() || stat.size > 16 * 1024 * 1024) throw Error('bundle_size');
    const rawBytes = fs.readFileSync(entryFile);
    if (crypto.createHash('sha256').update(rawBytes).digest('hex') !== hash) throw Error('bundle_changed');

    let manifest;
    if (kind === 'drpy') {
      manifest = require('./drpy-schema.cjs').validateManifest(JSON.parse(rawBytes.toString('utf8')));
      stateDir = path.join(rootDir, 'drpy-state', manifest.sourceId);
      for (const [otherHash, other] of activeRuntimes) {
        if (other.kind !== 'drpy' || other.sourceId !== manifest.sourceId) continue;
        if (other.active) throw Error('drpy_source_busy');
        activeRuntimes.delete(otherHash);
        await stopInstance(other);
      }
    }

    if ((releaseEpochs.get(hash) || 0) !== epoch || shuttingDown || resetting) throw Error('bundle_released');
    fs.mkdirSync(stateDir, { recursive: true, mode: 0o700 });
    if (kind === 'catpaw') syncPanConfigToState(stateDir);

    const worker = new Worker(kind === 'drpy' ? path.join(__dirname, 'drpy-worker.cjs') : __filename, {
      workerData: kind === 'drpy' ? { manifest, state: stateDir } : { script: entryFile, state: stateDir },
      stdout: true,
      stderr: true,
      resourceLimits: { maxOldGenerationSizeMb: kind === 'drpy' ? 128 : 256 }
    });
    worker.stdout.resume();
    worker.stderr.resume();

    const inst = {
      worker,
      kind,
      sourceId: manifest?.sourceId,
      ready: null,
      port: 0,
      active: 0,
      used: Date.now(),
      played: 0,
      manager: null,
      playedPaths: new Set(),
      http: kind === 'drpy' ? new (require('./drpy-http.cjs').SourceHttp)(manifest) : null,
      callTimer: null
    };

    inst.ready = new Promise((resolve, reject) => {
      const startTimer = setTimeout(() => {
        stopInstance(inst);
        reject(Error('bundle_timeout'));
      }, 25000);

      const markReady = msg => {
        clearTimeout(startTimer);
        if (Number.isInteger(msg.port) && msg.port > 0 && msg.port < 65536) {
          inst.port = msg.port;
          resolve(inst);
        } else {
          stopInstance(inst);
          reject(Error('bundle_start_failed'));
        }
      };

      if (kind === 'catpaw') {
        worker.once('message', markReady);
      } else {
        worker.on('message', msg => {
          if (msg.kind === 'ready') markReady(msg);
          else if (msg.kind === 'fatal') markReady({});
          else if (msg.kind === 'http' || msg.kind === 'cancel') inst.http.receive(msg);
          else if (msg.kind === 'playback') inst.played = Date.now();
          else if (msg.kind === 'call-start') {
            clearTimeout(inst.callTimer);
            const waitMs = Math.max(1, Math.min(21000, msg.deadline - Date.now() + 500));
            inst.callTimer = setTimeout(() => stopInstance(inst), waitMs);
          } else if (msg.kind === 'call-end') {
            clearTimeout(inst.callTimer);
            inst.callTimer = null;
          }
        });
      }

      worker.on('error', () => {
        clearTimeout(startTimer);
        reject(Error('bundle_start_failed'));
      });
      worker.once('exit', () => {
        try { inst.http?.close(); } catch (_) {}
        clearTimeout(inst.callTimer);
        try { inst.manager?.close(); } catch (_) {}
        clearTimeout(startTimer);
        if (activeRuntimes.get(hash) === inst) activeRuntimes.delete(hash);
        reject(Error('bundle_exited'));
      });
    });

    activeRuntimes.set(hash, inst);
    return inst;
  }

  async function openSettingsSession(inst) {
    if (inst.kind === 'drpy') throw Error('settings_unavailable');
    if (inst.manager) return inst.manager.open();

    const cookieName = 'kino_' + crypto.randomBytes(12).toString('hex');
    const cookieToken = crypto.randomBytes(32).toString('hex');
    let oneTimeTicket = '';
    let sessionExpiresAt = Date.now() + 15 * 60 * 1000;
    const backendOrigin = `http://127.0.0.1:${inst.port}`;

    const mgrServer = http.createServer((req, res) => {
      req.on('error', () => {});
      res.on('error', () => {});
      const addr = mgrServer.address();
      if (!addr || typeof addr !== 'object' || !addr.port) {
        return sendJson(res, 503, { error: 'settings_unavailable' });
      }
      const mgrOrigin = `http://127.0.0.1:${addr.port}`;
      if (req.headers.host !== `127.0.0.1:${addr.port}` || (req.headers.origin && req.headers.origin !== mgrOrigin)) {
        return sendJson(res, 403, { error: 'forbidden' });
      }
      res.setHeader('Referrer-Policy', 'no-referrer');
      res.setHeader('X-Frame-Options', 'DENY');
      res.setHeader('Cache-Control', 'no-store');

      if (oneTimeTicket && req.method === 'GET' && req.url === '/authorize/' + oneTimeTicket) {
        oneTimeTicket = '';
        res.writeHead(303, {
          Location: '/website',
          'Set-Cookie': `${cookieName}=${cookieToken}; Path=/; HttpOnly; SameSite=Strict`
        });
        return res.end();
      }
      const hasValidCookie = (req.headers.cookie || '')
        .split(';')
        .some(part => part.trim() === `${cookieName}=${cookieToken}`);
      if (Date.now() > sessionExpiresAt || !hasValidCookie) {
        return sendJson(res, 403, { error: 'settings_session_expired' });
      }
      sessionExpiresAt = Date.now() + 15 * 60 * 1000;
      if (!req.url.startsWith('/') || req.url.startsWith('//')) {
        return sendJson(res, 400, { error: 'path' });
      }

      const fwdHeaders = { ...req.headers, host: `127.0.0.1:${inst.port}` };
      delete fwdHeaders.cookie;
      delete fwdHeaders.origin;
      delete fwdHeaders['accept-encoding'];

      const upstream = http.request(backendOrigin + req.url, { method: req.method, headers: fwdHeaders }, src => {
        const outHeaders = { ...src.headers };
        delete outHeaders['set-cookie'];
        delete outHeaders['access-control-allow-origin'];
        const rewriteText = str => str.split(backendOrigin).join(mgrOrigin);
        if (outHeaders.location) outHeaders.location = rewriteText(outHeaders.location);
        const isText = /json|text\/|javascript/i.test(String(outHeaders['content-type'] || ''));
        if (!isText) {
          res.writeHead(src.statusCode, outHeaders);
          src.pipe(res);
        } else {
          delete outHeaders['content-length'];
          delete outHeaders['content-encoding'];
          let size = 0;
          const chunks = [];
          src.on('data', chunk => {
            size += chunk.length;
            if (size > 24 * 1024 * 1024) {
              src.destroy();
              res.destroy();
            } else {
              chunks.push(chunk);
            }
          });
          src.on('end', () => {
            if (!res.destroyed) {
              res.writeHead(src.statusCode, outHeaders);
              res.end(rewriteText(Buffer.concat(chunks).toString('utf8')));
            }
          });
        }
        src.on('error', () => res.destroy());
      });
      upstream.setTimeout(30000, () => upstream.destroy());
      upstream.on('error', () => {
        if (!res.headersSent) sendJson(res, 502, { error: 'settings_request_failed' });
        else res.destroy();
      });
      res.on('close', () => upstream.destroy());
      req.pipe(upstream);
    });

    mgrServer.on('error', () => {});
    await new Promise((resolve, reject) => {
      mgrServer.once('error', reject);
      mgrServer.listen(0, '127.0.0.1', resolve);
    });

    const reaper = setInterval(() => {
      if (Date.now() > sessionExpiresAt) handle.close();
    }, 60000);
    reaper.unref();

    const handle = inst.manager = {
      open() {
        oneTimeTicket = crypto.randomBytes(32).toString('hex');
        sessionExpiresAt = Date.now() + 15 * 60 * 1000;
        const addr = mgrServer.address();
        if (!addr || typeof addr !== 'object' || !addr.port) throw Error('settings_unavailable');
        return `http://127.0.0.1:${addr.port}/authorize/${oneTimeTicket}`;
      },
      close() {
        clearInterval(reaper);
        try {
          mgrServer.close();
          mgrServer.closeAllConnections?.();
        } catch (_) {}
        inst.manager = null;
      }
    };
    return handle.open();
  }

  function syncPanConfigToState(stateDir) {
    try {
      const srcPath = path.join(rootDir, 'wexfnwconfig.json');
      if (!fs.existsSync(srcPath)) return null;
      const incoming = JSON.parse(fs.readFileSync(srcPath, 'utf8'));
      const pan = incoming?.pan;
      if (!pan || typeof pan !== 'object') return null;

      const dstPath = path.join(stateDir, 'wexfnwconfig.json');
      let existing = {};
      if (fs.existsSync(dstPath)) {
        try { existing = JSON.parse(fs.readFileSync(dstPath, 'utf8')) || {}; } catch (_) {}
      }
      if (!existing.pan || typeof existing.pan !== 'object') existing.pan = {};
      const forbidden = key => key === '__proto__' || key === 'constructor' || key === 'prototype';
      for (const [k, v] of Object.entries(pan)) {
        if (forbidden(k) || !v || typeof v !== 'object' || Array.isArray(v)) continue;
        const base = existing.pan[k] && typeof existing.pan[k] === 'object' ? existing.pan[k] : Object.create(null);
        const merged = Object.assign(Object.create(null), base);
        for (const [fk, fv] of Object.entries(v)) {
          if (!forbidden(fk)) merged[fk] = fv;
        }
        existing.pan[k] = merged;
      }
      fs.writeFileSync(dstPath, JSON.stringify(existing, null, 2) + '\n', 'utf8');
      return pan;
    } catch (_) {
      return null;
    }
  }

  function callBackendJson(backendOrigin, method, reqPath, bodyObj) {
    return new Promise((resolve, reject) => {
      const encoded = bodyObj !== undefined ? Buffer.from(JSON.stringify(bodyObj), 'utf8') : null;
      const headers = { host: new URL(backendOrigin).host };
      if (encoded) {
        headers['content-type'] = 'application/json; charset=utf-8';
        headers['content-length'] = String(encoded.length);
      }
      const req = http.request(backendOrigin + reqPath, { method, headers }, resp => {
        let size = 0;
        const chunks = [];
        resp.on('data', chunk => {
          size += chunk.length;
          if (size > 16 * 1024 * 1024) {
            resp.destroy();
            reject(Error('too_large'));
          } else {
            chunks.push(chunk);
          }
        });
        resp.on('end', () => resolve({
          status: resp.statusCode || 500,
          headers: resp.headers,
          text: Buffer.concat(chunks).toString('utf8')
        }));
        resp.on('error', reject);
      });
      req.setTimeout(35000, () => req.destroy(Error('timeout')));
      req.on('error', err => {
        if (err && (err.code === 'ECONNREFUSED' || err.code === 'ECONNRESET' || err.code === 'ECONNABORTED')) {
          err.deadBackend = true;
        }
        reject(err);
      });
      if (encoded) req.write(encoded);
      req.end();
    });
  }

  function isSafeProxyTail(tail) {
    if (typeof tail !== 'string') return false;
    if (/[\x00-\x1f\x7f\\]/.test(tail) || /%00|%5c/i.test(tail)) return false;
    for (const seg of tail.split('/')) {
      if (seg === '.' || seg === '..') return false;
      let decoded;
      try { decoded = decodeURIComponent(seg); } catch (_) { return false; }
      if (/[\x00-\x1f\x7f\\]/.test(decoded)) return false;
      for (const part of decoded.split('/')) {
        if (part === '.' || part === '..') return false;
      }
    }
    return true;
  }

  function isAdminPath(pathname) {
    if (typeof pathname !== 'string' || !pathname.startsWith('/')) return true;
    if (/^\/(?:website|config|full-config|admin|authorize|_)(?:\/|$)/i.test(pathname)) return true;
    if (/^\/spider\/[^/]+\/[^/]+\/(?:website|config|admin)(?:\/|$)/i.test(pathname)) return true;
    return false;
  }

  function isSpiderProxyPath(pathname) {
    const m = /^\/spider\/([A-Za-z0-9._-]+)\/([A-Za-z0-9._-]+)\/proxy(?:\/(.*))?$/.exec(pathname);
    if (!m || m[1] === '.' || m[1] === '..' || m[2] === '.' || m[2] === '..') return false;
    return m[3] === undefined || isSafeProxyTail(m[3]);
  }

  function isStandardProxyPath(pathname) {
    const m = /^\/(?:api\/)?proxy(?:\/(.*))?$/.exec(pathname);
    if (m) return m[1] === undefined || isSafeProxyTail(m[1]);
    const apiMatch = /^\/api\/spider\/([A-Za-z0-9._-]+)\/([A-Za-z0-9._-]+)\/proxy(?:\/(.*))?$/.exec(pathname);
    if (!apiMatch || apiMatch[1] === '.' || apiMatch[1] === '..' || apiMatch[2] === '.' || apiMatch[2] === '..') {
      return false;
    }
    return apiMatch[3] === undefined || isSafeProxyTail(apiMatch[3]);
  }

  function normalizeProxyPath(pathname) {
    if (typeof pathname !== 'string' || !pathname.startsWith('/')) return null;
    const parts = [];
    for (const seg of pathname.split('/')) {
      let decoded;
      try { decoded = decodeURIComponent(seg); } catch (_) { return null; }
      parts.push(encodeURIComponent(decoded));
    }
    return parts.join('/');
  }

  function registerPlayedPath(inst, rawUrl, publicBase) {
    if (!inst?.playedPaths || typeof rawUrl !== 'string' || !rawUrl.startsWith(publicBase + '/')) return;
    let clean = rawUrl.trim();
    const pipeIdx = clean.indexOf('|');
    if (
      pipeIdx > publicBase.length &&
      /(?:^|&)\s*(?:cookie|referer|user-agent|origin|authorization)\s*=/i.test(clean.slice(pipeIdx + 1))
    ) {
      clean = clean.slice(0, pipeIdx).trim();
    }
    const atIdx = clean.search(/@(?:Referer|User-Agent|Cookie|Origin|Authorization)=/i);
    if (atIdx > publicBase.length) clean = clean.slice(0, atIdx).trim();
    const rel = clean.slice(publicBase.length);
    let pathname;
    try { pathname = new URL('http://127.0.0.1' + rel).pathname; } catch (_) { return; }
    if (isAdminPath(pathname) || !isSafeProxyTail(pathname.slice(1))) return;
    const key = normalizeProxyPath(pathname);
    if (!key) return;
    if (inst.playedPaths.size >= 256 && !inst.playedPaths.has(key)) {
      const oldest = inst.playedPaths.values().next().value;
      if (oldest !== undefined) inst.playedPaths.delete(oldest);
    }
    inst.playedPaths.add(key);
  }

  function harvestPlayedUrls(inst, bodyText, publicBase) {
    if (!inst?.playedPaths || typeof bodyText !== 'string') return;
    const unescaped = bodyText.includes('\\/') ? bodyText.replace(/\\\//g, '/') : bodyText;
    if (!unescaped.includes(publicBase)) return;

    const trimmed = bodyText.trimStart();
    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        const stack = [JSON.parse(bodyText)];
        let visited = 0;
        while (stack.length > 0 && visited < 512) {
          visited++;
          const cur = stack.pop();
          if (typeof cur === 'string') {
            if (cur.startsWith(publicBase + '/')) {
              registerPlayedPath(inst, cur, publicBase);
            } else if (cur.startsWith('[') || cur.startsWith('{')) {
              try {
                const inner = JSON.parse(cur);
                if (inner && typeof inner === 'object') stack.push(inner);
              } catch (_) {}
            }
          } else if (Array.isArray(cur)) {
            for (const item of cur) stack.push(item);
          } else if (cur && typeof cur === 'object') {
            for (const val of Object.values(cur)) stack.push(val);
          }
        }
      } catch (_) {}
    }

    let cursor = 0;
    while (cursor < unescaped.length) {
      const start = unescaped.indexOf(publicBase + '/', cursor);
      if (start < 0) break;
      let end = start + publicBase.length + 1;
      while (end < unescaped.length) {
        const ch = unescaped[end];
        if (ch === '"' || ch === "'" || ch === '\\' || ch === '\r' || ch === '\n' || ch === ' ' || ch === '\t' || ch === '<' || ch === '>') {
          break;
        }
        end++;
      }
      registerPlayedPath(inst, unescaped.slice(start, end), publicBase);
      cursor = end;
    }
  }

  async function onHostRequest(req, res) {
    req.on('error', () => {});
    res.on('error', () => {});
    try {
      if (shuttingDown || req.headers.origin || !req.url || !req.url.startsWith('/' + authSecret + '/')) {
        return sendJson(res, 403, { error: 'forbidden' });
      }
      const route = req.url.slice(authSecret.length + 2);
      if (route === 'health' && req.method === 'GET') {
        return sendJson(res, 200, { version: 1, runtime: process.versions.node });
      }
      if (route === '_reset' && req.method === 'POST') {
        if (resetting) return sendJson(res, 409, { error: 'runtime_reset' });
        resetting = true;
        try {
          const pending = activeBootstrap;
          pending?.cancel?.();
          await terminateWarmBootstrap();
          for (const h of new Set([...activeRuntimes.keys(), ...pendingLoads.keys()])) {
            releaseEpochs.set(h, (releaseEpochs.get(h) || 0) + 1);
          }
          const running = Array.from(activeRuntimes.values());
          activeRuntimes.clear();
          await Promise.all(running.map(stopInstance));
          await creationChain;
          await Promise.allSettled(Array.from(pendingLoads.values()));
          await pending?.done;
          return sendJson(res, 200, { reset: true });
        } finally {
          resetting = false;
        }
      }
      if (route === '_port-bootstrap' && req.method === 'POST') {
        return handlePortBootstrap(req, res);
      }

      const routeMatch = /^([a-f0-9]{64})(\/.*)$/.exec(route);
      if (!routeMatch) return sendJson(res, 404, { error: 'route' });
      const hash = routeMatch[1];
      const resource = routeMatch[2];

      if (resource === '/_release' && req.method === 'POST') {
        releaseEpochs.set(hash, (releaseEpochs.get(hash) || 0) + 1);
        const inst = activeRuntimes.get(hash);
        if (inst) {
          activeRuntimes.delete(hash);
          await stopInstance(inst);
        }
        return sendJson(res, 200, { released: true });
      }
      if (resource === '/_manage' && req.method === 'POST') {
        try {
          return sendJson(res, 200, { url: await openSettingsSession(await loadRuntime(hash)) });
        } catch (_) {
          return sendJson(res, 503, { error: 'settings_unavailable' });
        }
      }

      let normalizedPath;
      try {
        normalizedPath = new URL('http://127.0.0.1' + resource).pathname;
      } catch (_) {
        return sendJson(res, 400, { error: 'route' });
      }
      const rawPath = resource.split(/[?#]/)[0];
      const safeRawPath = rawPath.startsWith('/') && isSafeProxyTail(rawPath.slice(1));
      const isRead = req.method === 'GET' || req.method === 'HEAD';
      const spiderProxy = isRead && safeRawPath && isSpiderProxyPath(normalizedPath);
      const standardProxy = isRead && safeRawPath && isStandardProxyPath(normalizedPath);
      const canonPath = normalizeProxyPath(normalizedPath);
      const grantedPlay = isRead &&
        safeRawPath &&
        !isAdminPath(normalizedPath) &&
        isSafeProxyTail(normalizedPath.slice(1)) &&
        Boolean(canonPath && activeRuntimes.get(hash)?.playedPaths?.has(canonPath));
      const isMediaProxy = spiderProxy || standardProxy || grantedPlay;

      if (!isMediaProxy && !/^\/(t4(?:\?|$)|api\/|videos\/|stream\.)/.test(resource)) {
        return sendJson(res, 403, { error: 'route_not_exposed' });
      }

      let inst;
      try {
        inst = await loadRuntime(hash);
      } catch (_) {
        return sendJson(res, 503, { error: 'source_runtime_unavailable' });
      }
      if (res.destroyed) {
        if (inst.kind === 'drpy' && !inst.active) {
          if (activeRuntimes.get(hash) === inst) activeRuntimes.delete(hash);
          await stopInstance(inst);
        }
        return;
      }

      const hostAddr = httpServer?.address();
      if (!hostAddr || typeof hostAddr !== 'object' || !hostAddr.port) {
        return sendJson(res, 503, { error: 'source_runtime_unavailable' });
      }

      inst.active++;
      inst.used = Date.now();
      if (isMediaProxy || /[?&]play=/.test(resource)) inst.played = Date.now();
      res.once('close', () => {
        inst.active--;
        if (inst.kind === 'drpy' && resource === '/api/drpy' && !res.writableFinished && !inst.active) {
          if (activeRuntimes.get(hash) === inst) activeRuntimes.delete(hash);
          stopInstance(inst);
        }
      });

      const backendOrigin = `http://127.0.0.1:${inst.port}`;
      const publicBase = `http://127.0.0.1:${hostAddr.port}/${authSecret}/${hash}`;
      const escBackend = backendOrigin.replace(/\//g, '\\/');
      const escPublic = publicBase.replace(/\//g, '\\/');
      const rewriteUrls = text => text
        .split(backendOrigin).join(publicBase)
        .split(`http://localhost:${inst.port}`).join(publicBase)
        .split(escBackend).join(escPublic)
        .split(`http:\\/\\/localhost:${inst.port}`).join(escPublic);

      if (req.method === 'GET' && /^\/t4(?:\?|$)/.test(resource)) {
        try {
          const t4Resp = await callBackendJson(backendOrigin, 'GET', resource);
          if (t4Resp.status === 404) {
            let cfgResp = await callBackendJson(backendOrigin, 'GET', '/config');
            if (cfgResp.status !== 200) cfgResp = await callBackendJson(backendOrigin, 'GET', '/full-config');
            if (cfgResp.status === 200) {
              const cfg = JSON.parse(cfgResp.text);
              const rawSites = Array.isArray(cfg?.video?.sites)
                ? cfg.video.sites
                : (Array.isArray(cfg?.sites) ? cfg.sites : null);
              if (rawSites) {
                const sites = rawSites
                  .filter(s => s && typeof s === 'object' && typeof s.api === 'string' && s.api.startsWith('/spider/') && !SKIP_T4_KEYS.has(s.key))
                  .map(s => {
                    const isDouban = s.key === 'nodejs_douban' || /\/douban\//i.test(s.api);
                    return {
                      ...s,
                      type: 4,
                      searchable: isDouban ? 0 : (s.searchable ?? 1),
                      quickSearch: isDouban ? 0 : (s.quickSearch ?? 1),
                      api: `${publicBase}/api${s.api}`
                    };
                  });
                if (sites.length > 0 && !res.destroyed) {
                  return sendJson(res, 200, { sites });
                }
              }
            }
          }
          if (!res.destroyed) {
            res.writeHead(t4Resp.status, {
              'Content-Type': t4Resp.headers['content-type'] || 'application/json; charset=utf-8',
              'Cache-Control': 'no-store'
            });
            res.end(rewriteUrls(t4Resp.text));
          }
        } catch (err) {
          if (err?.deadBackend && activeRuntimes.get(hash) === inst) {
            activeRuntimes.delete(hash);
            stopInstance(inst);
          }
          if (!res.headersSent) sendJson(res, 502, { error: 'source_request_failed' });
          else res.destroy();
        }
        return;
      }

      if (req.method === 'GET' && /^\/api\/spider\/[A-Za-z0-9_-]+\/[0-9]+(?:\?|$)/.test(resource)) {
        const parsed = new URL('http://127.0.0.1' + resource);
        const spiderPath = parsed.pathname.slice(4);
        const qp = parsed.searchParams;
        try {
          const panSrc = path.join(rootDir, 'wexfnwconfig.json');
          const mtime = fs.existsSync(panSrc) ? fs.statSync(panSrc).mtimeMs : 0;
          if (mtime > 0 && inst.syncedPanMtime !== mtime) {
            inst.syncedPanMtime = mtime;
            const pan = syncPanConfigToState(path.join(rootDir, hash, 'state'));
            if (pan) {
              for (const provider of ['quark', 'uc', 'baidu']) {
                const ck = String(pan[provider]?.cookie || '');
                await callBackendJson(backendOrigin, 'PUT', `/website/api/credential/${provider}/cookie`, { value: ck }).catch(() => {});
              }
            }
          }
        } catch (_) {}

        if (!inst.initedSpiders) inst.initedSpiders = new Set();
        if (!inst.initedSpiders.has(spiderPath)) {
          inst.initedSpiders.add(spiderPath);
          try { await callBackendJson(backendOrigin, 'POST', spiderPath + '/init', {}); } catch (_) {}
        }

        try {
          let resp;
          if (qp.has('play')) {
            resp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/play', {
              flag: qp.get('flag') || '',
              id: qp.get('play') || '',
              flags: []
            });
          } else if (qp.has('ids')) {
            resp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/detail', {
              id: qp.get('ids') || ''
            });
          } else if (qp.has('wd')) {
            const pg = parseInt(qp.get('pg') || '1', 10) || 1;
            const wd = qp.get('wd') || '';
            resp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/search', {
              wd, key: wd, quick: false, page: pg, pg
            });
          } else if (qp.has('t') || qp.has('pg')) {
            const tid = qp.get('t') || '';
            const pg = parseInt(qp.get('pg') || '1', 10) || 1;
            const extend = {};
            const rawExt = qp.get('ext') || '';
            if (rawExt && rawExt.length <= 8192) {
              let parsedExt = null;
              try {
                parsedExt = JSON.parse(rawExt);
              } catch (_) {
                try {
                  const b64 = rawExt.replace(/-/g, '+').replace(/_/g, '/');
                  const padded = b64 + '='.repeat((4 - (b64.length % 4)) % 4);
                  parsedExt = JSON.parse(Buffer.from(padded, 'base64').toString('utf8'));
                } catch (_) {}
              }
              if (parsedExt && typeof parsedExt === 'object' && !Array.isArray(parsedExt)) {
                for (const [ek, ev] of Object.entries(parsedExt)) {
                  if (!ek || ek.length > 64 || ek === '__proto__' || ek === 'constructor' || ek === 'prototype') continue;
                  if (typeof ev === 'string' || typeof ev === 'number' || typeof ev === 'boolean') {
                    const sv = String(ev);
                    if (sv) extend[ek] = sv;
                  }
                }
              }
            }
            for (const k of ['class', 'area', 'year', 'by', 'lang', 'cateId', 'type', 'tid']) {
              if (qp.get(k)) extend[k] = qp.get(k);
            }
            resp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/category', {
              id: tid, tid, page: pg, pg, filter: true, extend
            });
          } else {
            resp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/home', { filter: true });
            try {
              const homeObj = JSON.parse(resp.text);
              if (homeObj && typeof homeObj === 'object' && (!Array.isArray(homeObj.list) || homeObj.list.length === 0)) {
                const vodResp = await callBackendJson(backendOrigin, 'POST', spiderPath + '/homeVod', {});
                if (vodResp.status === 200) {
                  const vodObj = JSON.parse(vodResp.text);
                  if (Array.isArray(vodObj?.list) && vodObj.list.length > 0) {
                    homeObj.list = vodObj.list;
                    resp.text = JSON.stringify(homeObj);
                  }
                }
              }
            } catch (_) {}
          }

          if (!res.destroyed) {
            const rewritten = rewriteUrls(resp.text);
            if (qp.has('play')) harvestPlayedUrls(inst, rewritten, publicBase);
            res.writeHead(resp.status, {
              'Content-Type': 'application/json; charset=utf-8',
              'Cache-Control': 'no-store'
            });
            res.end(rewritten);
          }
        } catch (err) {
          if (err?.deadBackend && activeRuntimes.get(hash) === inst) {
            activeRuntimes.delete(hash);
            stopInstance(inst);
          }
          if (!res.headersSent) sendJson(res, 502, { error: 'source_request_failed' });
          else res.destroy();
        }
        return;
      }

      const fwdHeaders = { ...req.headers, host: `127.0.0.1:${inst.port}` };
      delete fwdHeaders.origin;
      delete fwdHeaders['accept-encoding'];
      if (!isMediaProxy) {
        delete fwdHeaders.authorization;
        delete fwdHeaders.cookie;
      }

      const upstream = http.request(backendOrigin + resource, { method: req.method, headers: fwdHeaders }, src => {
        const contentType = String(src.headers['content-type'] || '');
        const isPartial = src.statusCode === 206 || Boolean(req.headers.range);
        const shouldRewrite = /json|mpegurl/i.test(contentType) || (/text\//i.test(contentType) && !isPartial);
        const outHeaders = { ...src.headers };
        delete outHeaders['set-cookie'];
        delete outHeaders['access-control-allow-origin'];

        if (outHeaders.location) {
          try {
            const absLoc = new URL(outHeaders.location, backendOrigin + resource).href;
            outHeaders.location = rewriteUrls(absLoc);
            if (isMediaProxy) registerPlayedPath(inst, outHeaders.location, publicBase);
          } catch (_) {
            delete outHeaders.location;
          }
        }

        if (shouldRewrite) {
          delete outHeaders['content-length'];
          delete outHeaders['content-encoding'];
          let size = 0;
          const chunks = [];
          src.on('data', chunk => {
            size += chunk.length;
            if (size > 16 * 1024 * 1024) {
              src.destroy();
              res.destroy();
            } else {
              chunks.push(chunk);
            }
          });
          src.on('end', () => {
            if (res.destroyed) return;
            let body = rewriteUrls(Buffer.concat(chunks).toString('utf8'));
            if (/[?&]play=/.test(resource) && /json/i.test(contentType)) {
              harvestPlayedUrls(inst, body, publicBase);
            }
            if (/mpegurl/i.test(contentType)) {
              const resolvePlaylistUri = val => {
                if (!val || /^(data:|https?:)/i.test(val)) return rewriteUrls(val);
                try { return rewriteUrls(new URL(val, backendOrigin + resource).href); }
                catch (_) { return rewriteUrls(val); }
              };
              body = body
                .split('\n')
                .map(line => line.startsWith('#')
                  ? line.replace(/URI="([^"]+)"/g, (_, v) => `URI="${resolvePlaylistUri(v)}"`)
                  : resolvePlaylistUri(line.trim()))
                .join('\n');
              if (isMediaProxy) harvestPlayedUrls(inst, body, publicBase);
            }
            if (!res.headersSent) res.writeHead(src.statusCode, outHeaders);
            res.end(body);
          });
          src.on('error', () => res.destroy());
        } else {
          if (!res.headersSent) res.writeHead(src.statusCode, outHeaders);
          src.pipe(res);
          src.on('error', () => res.destroy());
        }
      });

      if (!isMediaProxy) upstream.setTimeout(30000, () => upstream.destroy());
      upstream.on('error', err => {
        if (err && (err.code === 'ECONNREFUSED' || err.code === 'ECONNRESET' || err.code === 'ECONNABORTED') && activeRuntimes.get(hash) === inst) {
          activeRuntimes.delete(hash);
          stopInstance(inst);
        }
        if (!res.headersSent) sendJson(res, 502, { error: 'source_request_failed' });
        else res.destroy();
      });
      res.on('close', () => upstream.destroy());
      req.pipe(upstream);
    } catch (_) {
      if (!res.headersSent) sendJson(res, 500, { error: 'internal_error' });
      else try { res.destroy(); } catch (_) {}
    }
  }

  function writeReadyFile(port, seq) {
    const tmpPath = `${readyFile}.tmp.${process.pid}.${++readySeqCounter}`;
    const doc = seq > 0 ? { version: 1, port, secret: authSecret, seq } : { version: 1, port, secret: authSecret };
    fs.writeFileSync(tmpPath, JSON.stringify(doc), { mode: 0o600 });
    fs.renameSync(tmpPath, readyFile);
  }

  function buildHostServer() {
    const srv = http.createServer(onHostRequest);
    srv.requestTimeout = 0;
    srv.headersTimeout = 10000;
    srv.on('error', () => {
      if (!shuttingDown && srv === httpServer) scheduleRebind(0);
    });
    return srv;
  }

  async function rebindHost(seq) {
    if (shuttingDown) return;
    const replacement = buildHostServer();
    try {
      await new Promise((resolve, reject) => {
        const onErr = err => { replacement.off('listening', onOk); reject(err); };
        const onOk = () => { replacement.off('error', onErr); resolve(); };
        replacement.once('error', onErr);
        replacement.once('listening', onOk);
        replacement.listen(0, '127.0.0.1');
      });
    } catch (_) {
      try { replacement.close(); } catch (_) {}
      return;
    }
    if (shuttingDown) {
      try { replacement.close(); } catch (_) {}
      return;
    }

    const oldServer = httpServer;
    httpServer = replacement;
    try {
      oldServer?.close();
      oldServer?.closeAllConnections?.();
    } catch (_) {}

    activeBootstrap?.cancel?.();
    for (const h of new Set([...activeRuntimes.keys(), ...pendingLoads.keys()])) {
      releaseEpochs.set(h, (releaseEpochs.get(h) || 0) + 1);
    }
    const oldInstances = Array.from(activeRuntimes.values());
    activeRuntimes.clear();
    await Promise.race([
      Promise.allSettled(oldInstances.map(stopInstance)),
      new Promise(resolve => setTimeout(resolve, 1500))
    ]);

    if (seq > lastRebindSeq) lastRebindSeq = seq;
    const addr = replacement.address();
    if (addr && typeof addr === 'object' && addr.port && !shuttingDown) {
      try { writeReadyFile(addr.port, lastRebindSeq); } catch (_) {}
    }
  }

  function scheduleRebind(seq = 0) {
    rebindChain = rebindChain.then(() => rebindHost(seq), () => rebindHost(seq));
    return rebindChain;
  }

  function pollRebindTrigger() {
    if (shuttingDown) return;
    let raw;
    try {
      if (!fs.existsSync(rebindFile)) return;
      raw = fs.readFileSync(rebindFile, 'utf8');
    } catch (_) {
      return;
    }
    try { fs.unlinkSync(rebindFile); } catch (_) {}
    let seq = 0;
    try {
      const parsed = JSON.parse(raw);
      if (Number.isSafeInteger(parsed?.seq) && parsed.seq > 0) seq = parsed.seq;
    } catch (_) {}
    scheduleRebind(seq || (lastRebindSeq + 1));
  }

  function probeListenerAlive() {
    return new Promise(resolve => {
      const addr = httpServer?.address();
      if (!addr || typeof addr !== 'object' || !addr.port) return resolve(false);
      let settled = false;
      const done = ok => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        try { sock.destroy(); } catch (_) {}
        resolve(ok);
      };
      const sock = net.connect({ host: '127.0.0.1', port: addr.port });
      const timer = setTimeout(() => done(false), 400);
      sock.once('connect', () => done(true));
      sock.once('error', () => done(false));
    });
  }

  httpServer = buildHostServer();
  httpServer.listen(0, '127.0.0.1', () => {
    const addr = httpServer?.address();
    if (addr && typeof addr === 'object' && addr.port) {
      writeReadyFile(addr.port, 0);
    }
  });

  let prevTick = Date.now();
  let probeInFlight = false;
  const heartbeat = setInterval(() => {
    if (shuttingDown) return;
    pollRebindTrigger();
    const now = Date.now();
    const gap = now - prevTick;
    prevTick = now;
    if (embedded && gap > 3000 && !probeInFlight) {
      probeInFlight = true;
      probeListenerAlive().then(
        alive => {
          probeInFlight = false;
          if (!alive && !shuttingDown) scheduleRebind(0);
        },
        () => { probeInFlight = false; }
      );
    }
  }, 400);
  if (!embedded) heartbeat.unref();

  let dirWatcher = null;
  try {
    dirWatcher = fs.watch(rootDir, (_, filename) => {
      if (!filename || filename === 'rebind.json') pollRebindTrigger();
    });
    dirWatcher.on('error', () => {});
    dirWatcher.unref();
  } catch (_) {}

  const shutdown = async () => {
    if (shuttingDown) return;
    shuttingDown = true;
    clearInterval(heartbeat);
    try { dirWatcher?.close(); } catch (_) {}
    activeBootstrap?.cancel?.();
    await terminateWarmBootstrap();
    try {
      httpServer?.close();
      httpServer?.closeAllConnections?.();
    } catch (_) {}
    await Promise.allSettled(Array.from(activeRuntimes.values()).map(stopInstance));
    try { fs.unlinkSync(readyFile); } catch (_) {}
    try { fs.unlinkSync(rebindFile); } catch (_) {}
    process.exit(0);
  };

  if (!embedded) {
    process.on('SIGTERM', shutdown);
    process.on('SIGINT', shutdown);
    process.stdin.resume();
    process.stdin.on('end', shutdown);
  }
}
