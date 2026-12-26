// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { parentPort, workerData } = require('node:worker_threads');
const fs = require('node:fs');
const crypto = require('node:crypto');
const { extractKnownPlugin, MAX } = require('./drpy-guard-extractor.cjs');
const { FTY_ADAPTERS, extractFty } = require('./drpy-fty-extractor.cjs');
const { WEX_ADAPTERS, VOD_WEX_ADAPTERS, extractWex } = require('./drpy-wex-extractor.cjs');

const FTY_VOD_SET = new Set([
  'jpys-v1', 'jpj-v1', 'nmyswv-v1', 'hmys-v1', 'app99-v1',
  'appsx-v1', 'newcz-v1', 'libvio-v1', 'ygp-v1', 'jumitv-v1',
]);
const FTY_LIVE_SET = new Set([
  'kanqiu-v1', 'doubao-v1', 'livegz-v1', 'alllive-v1', 'tingshu275-v1', 'yueting-v1',
]);
const WEX_VOD_SET = new Set(VOD_WEX_ADAPTERS);

const DIRECT_ADAPTER_FILES = {
  'dm84-v1': './drpy-dm84-adapter.cjs',
  'auete-v1': './drpy-auete-adapter.cjs',
  'bttwoo-v1': './drpy-bttwoo-adapter.cjs',
  'appgz-v1': './drpy-appgz-adapter.cjs',
  't4-v1': './drpy-t4-adapter.cjs',
  'apptt-v1': './drpy-apptt-adapter.cjs',
  'fy-v1': './drpy-fy-adapter.cjs',
};

const PASSTHROUGH_ERRORS = new Set(['guard_artifact_unsupported', 'guard_artifact_integrity']);
const REUSABLE_IDLE_MS = 30000;

function readVerifiedArtifact(filePath, expectedSha256) {
  const lstat = fs.lstatSync(filePath);
  if (!lstat.isFile() || lstat.isSymbolicLink() || !lstat.size || lstat.size > MAX) {
    throw new Error('invalid_artifact');
  }
  const flags = fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0);
  const fd = fs.openSync(filePath, flags);
  let buf;
  try {
    const fstat = fs.fstatSync(fd);
    if (!fstat.isFile() || !fstat.size || fstat.size > MAX) {
      throw new Error('invalid_artifact');
    }
    buf = Buffer.alloc(fstat.size);
    let pos = 0;
    while (pos < buf.length) {
      const n = fs.readSync(fd, buf, pos, buf.length - pos, pos);
      if (n <= 0) throw new Error('guard_artifact_integrity');
      pos += n;
    }
    if (fs.readSync(fd, Buffer.alloc(1), 0, 1, pos) > 0) {
      throw new Error('guard_artifact_integrity');
    }
  } finally {
    fs.closeSync(fd);
  }
  const digest = crypto.createHash('sha256').update(buf).digest('hex');
  if (digest !== expectedSha256) {
    throw new Error('guard_artifact_integrity');
  }
  return buf;
}

function executeBootstrap(job) {
  const bytes = readVerifiedArtifact(job.file, job.hash);
  const adapter = job.adapter;
  const isFty = FTY_ADAPTERS.includes(adapter);
  const isWex = WEX_ADAPTERS.includes(adapter);

  if (!isFty && !isWex && !Object.prototype.hasOwnProperty.call(DIRECT_ADAPTER_FILES, adapter)) {
    throw new Error('invalid_artifact');
  }

  let config;
  let adapterModule;
  if (isFty) {
    config = extractFty(bytes, adapter, job.extension);
    adapterModule = FTY_VOD_SET.has(adapter)
      ? './drpy-fty-vod-adapter.cjs'
      : FTY_LIVE_SET.has(adapter)
        ? './drpy-fty-live-adapter.cjs'
        : './drpy-fty-pan-adapter.cjs';
  } else if (isWex) {
    config = extractWex(bytes, adapter, job.extension);
    adapterModule = WEX_VOD_SET.has(adapter)
      ? './drpy-wex-vod-adapter.cjs'
      : './drpy-wex-pan-adapter.cjs';
  } else {
    config = adapter === 't4-v1'
      ? require('./drpy-t4-extractor.cjs').extractT4(bytes, job.extension)
      : adapter === 'apptt-v1'
        ? require('./drpy-apptt-extractor.cjs').extractAppTT(bytes, job.extension)
        : adapter === 'fy-v1'
          ? require('./drpy-fy-extractor.cjs').extractFy(bytes)
          : extractKnownPlugin(bytes, adapter);
    adapterModule = DIRECT_ADAPTER_FILES[adapter];
  }

  const rule = require(adapterModule)(config);
  return { version: 1, rule, origin: config.origin };
}

function dispatchJob(job, markReusable) {
  try {
    const result = executeBootstrap(job);
    parentPort.postMessage(markReusable ? { ...result, reusable: true } : result);
  } catch (err) {
    const code = err && PASSTHROUGH_ERRORS.has(err.message) ? err.message : 'guard_artifact_invalid';
    parentPort.postMessage(markReusable ? { error: code, reusable: true } : { error: code });
  }
}

if (workerData && workerData.reusable) {
  let timer = null;
  const armIdleTimeout = () => {
    clearTimeout(timer);
    timer = setTimeout(() => process.exit(0), REUSABLE_IDLE_MS);
    if (timer.unref) timer.unref();
  };
  parentPort.on('message', job => {
    armIdleTimeout();
    dispatchJob(job, true);
  });
  armIdleTimeout();
  dispatchJob(workerData, true);
} else {
  dispatchJob(workerData, false);
}
