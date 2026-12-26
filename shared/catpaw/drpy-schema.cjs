// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const HASH = /^[a-f0-9]{64}$/;
const RUNTIME = 'drpy2-ca23ffdb-1';
const MAX_MANIFEST = 16 * 1024 * 1024;
const MAX_RESULT = 6 * 1024 * 1024;

const HEADER_NAME_RE = /^[!#$%&'*+.^_`|~0-9a-z-]+$/i;
const FORBIDDEN_HEADER_RE = /^(host|content-length|connection|transfer-encoding)$/i;
const HEADER_CTRL_RE = /[\r\n\0]/;

const MANIFEST_KEYS = new Set([
  'kind',
  'version',
  'runtime',
  'sourceId',
  'origin',
  'rule',
  'headers',
  'requestTimeoutMs',
  'modules',
]);

const CALL_KEYS = new Set(['version', 'method', 'args']);

function isPlainObject(v) {
  return Boolean(v) && typeof v === 'object' && !Array.isArray(v);
}

function validateOriginUrl(rawOrigin) {
  let parsed;
  try {
    parsed = new URL(rawOrigin);
  } catch (_) {
    throw new Error('drpy_origin');
  }
  if (
    (parsed.protocol !== 'http:' && parsed.protocol !== 'https:' && parsed.protocol !== 'pkg:') ||
    !parsed.hostname ||
    parsed.username ||
    parsed.password ||
    parsed.hash
  ) {
    throw new Error('drpy_origin');
  }
  return parsed;
}

function validateModules(modules, originUrl) {
  if (!isPlainObject(modules) || Object.keys(modules).length > 32) {
    throw new Error('drpy_modules');
  }
  let totalBytes = 0;
  for (const [spec, code] of Object.entries(modules)) {
    let uri;
    try {
      uri = new URL(spec);
    } catch (_) {
      throw new Error('drpy_modules');
    }
    if (
      originUrl.protocol !== 'pkg:' ||
      uri.protocol !== 'pkg:' ||
      uri.host !== originUrl.host ||
      uri.username ||
      uri.password ||
      uri.search ||
      uri.hash ||
      uri.href !== spec ||
      spec.length > 8192 ||
      typeof code !== 'string'
    ) {
      throw new Error('drpy_modules');
    }
    totalBytes += Buffer.byteLength(code);
    if (totalBytes > MAX_RESULT) {
      throw new Error('drpy_modules');
    }
  }
}

function validateHeaders(headers) {
  if (!isPlainObject(headers) || Object.keys(headers).length > 64) {
    throw new Error('drpy_headers');
  }
  for (const [name, val] of Object.entries(headers)) {
    if (
      !HEADER_NAME_RE.test(name) ||
      FORBIDDEN_HEADER_RE.test(name) ||
      typeof val !== 'string' ||
      val.length > 8192 ||
      HEADER_CTRL_RE.test(val)
    ) {
      throw new Error('drpy_headers');
    }
  }
}

function validateManifest(manifest) {
  if (
    !isPlainObject(manifest) ||
    Object.keys(manifest).some(k => !MANIFEST_KEYS.has(k)) ||
    manifest.kind !== 'drpy' ||
    manifest.version !== 1 ||
    manifest.runtime !== RUNTIME ||
    !HASH.test(manifest.sourceId) ||
    typeof manifest.rule !== 'string' ||
    !manifest.rule.trim() ||
    Buffer.byteLength(manifest.rule) > MAX_RESULT
  ) {
    throw new Error('drpy_manifest');
  }

  const originUrl = validateOriginUrl(manifest.origin);
  const modules = manifest.modules ?? {};
  validateModules(modules, originUrl);
  validateHeaders(manifest.headers);

  const timeoutMs = manifest.requestTimeoutMs ?? 10000;
  if (!Number.isInteger(timeoutMs) || timeoutMs < 100 || timeoutMs > 15000) {
    throw new Error('drpy_timeout');
  }
  return { ...manifest, modules, requestTimeoutMs: timeoutMs };
}

function validateCall(call) {
  if (
    !isPlainObject(call) ||
    Object.keys(call).some(k => !CALL_KEYS.has(k)) ||
    call.version !== 1 ||
    !Array.isArray(call.args)
  ) {
    throw new Error('drpy_call');
  }

  const args = call.args;
  const isBoundedStr = v => typeof v === 'string' && v.length <= 256 * 1024;
  const isValidPage = v => Number.isSafeInteger(v) && v > 0 && v < 1000000;

  let valid = false;
  switch (call.method) {
    case 'home':
      valid = args.length === 1 && typeof args[0] === 'boolean';
      break;
    case 'homeVod':
      valid = args.length === 0;
      break;
    case 'category':
      valid = args.length === 4 && isBoundedStr(args[0]) && isValidPage(args[1]) && typeof args[2] === 'boolean' && isPlainObject(args[3]);
      break;
    case 'search':
      valid = args.length === 3 && isBoundedStr(args[0]) && typeof args[1] === 'boolean' && isValidPage(args[2]);
      break;
    case 'detail':
      valid = args.length === 1 && isBoundedStr(args[0]);
      break;
    case 'play':
      valid = args.length === 3 && isBoundedStr(args[0]) && isBoundedStr(args[1]) && Array.isArray(args[2]) && args[2].every(isBoundedStr);
      break;
    case 'action':
      valid = args.length === 1 && isBoundedStr(args[0]);
      break;
  }

  if (!valid) {
    throw new Error('drpy_method_arguments');
  }
  return call;
}

module.exports = { HASH, RUNTIME, MAX_MANIFEST, MAX_RESULT, validateManifest, validateCall };
