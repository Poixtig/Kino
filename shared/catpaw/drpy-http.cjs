// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const dns = require('node:dns');
const http = require('node:http');
const https = require('node:https');
const net = require('node:net');
const zlib = require('node:zlib');
const iconv = require('./drpy-encoding.cjs');
const { MAX_RESULT } = require('./drpy-schema.cjs');

const DOH_CACHE_TTL_MS = 10 * 60 * 1000;
const DOH_CACHE_LIMIT = 256;
const DOH_RESOLVERS = [
  'https://223.5.5.5/resolve?type=1&name=',
  'https://1.12.12.12/resolve?type=1&name='
];

const GBK_ALIASES = new Set([
  'gbk', 'gb2312', 'gb231280', 'csgb2312', 'csiso58gb231280',
  'chinese', 'isoir58', 'xgbk', 'cp936', 'ms936', 'windows936'
]);
const BIG5_ALIASES = new Set([
  'big5', 'big5hkscs', 'cnbig5', 'csbig5', 'xxbig5', 'cp950', 'windows950'
]);
const ALLOWED_METHODS = new Set(['GET', 'POST', 'HEAD', 'PUT', 'PATCH', 'DELETE', 'OPTIONS']);
const REDIRECT_STATUSES = new Set([301, 302, 303, 307, 308]);
const RETRYABLE_NET_CODES = new Set([
  'ENOTFOUND', 'EAI_AGAIN', 'ESERVFAIL', 'ECONNREFUSED', 'ECONNRESET', 'ETIMEDOUT'
]);

const dohCache = new Map();

function isPublicHostname(host) {
  const normalized = String(host || '').trim().toLowerCase().replace(/\.$/, '');
  if (!normalized || net.isIP(normalized) !== 0) return false;
  if (
    normalized === 'localhost' ||
    normalized.endsWith('.localhost') ||
    normalized.endsWith('.local') ||
    normalized.endsWith('.invalid') ||
    normalized.endsWith('.test') ||
    normalized.endsWith('.example')
  ) {
    return false;
  }
  return normalized.includes('.');
}

function isReservedOrFakeIp(addr) {
  const text = String(addr || '').trim();
  if (!text) return true;
  const family = net.isIP(text);
  if (family === 4) {
    const octets = text.split('.').map(Number);
    if (octets.length !== 4 || octets.some(n => !Number.isInteger(n) || n < 0 || n > 255)) return true;
    const [o0, o1] = octets;
    return o0 === 0 || o0 === 127 || (o0 === 198 && (o1 === 18 || o1 === 19)) || o0 >= 240;
  }
  if (family === 6) {
    const lower = text.toLowerCase();
    return lower === '::' || lower === '::1' || lower === '0:0:0:0:0:0:0:0' || lower === '0:0:0:0:0:0:0:1';
  }
  return true;
}

function fetchDohRecord(url, timeoutMs) {
  return new Promise(resolve => {
    let finished = false;
    let req = null;
    const settle = ip => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      try { req?.destroy(); } catch (_) {}
      resolve(ip);
    };
    const timer = setTimeout(() => settle(''), Math.max(300, Math.min(timeoutMs, 1800)));
    req = https.get(url, { headers: { Accept: 'application/dns-json, application/json' } }, res => {
      if (res.statusCode !== 200) {
        res.resume();
        return settle('');
      }
      let total = 0;
      const parts = [];
      res.on('data', chunk => {
        total += chunk.length;
        if (total > 65536) settle('');
        else parts.push(chunk);
      });
      res.on('end', () => {
        try {
          const parsed = JSON.parse(Buffer.concat(parts).toString('utf8'));
          const answers = Array.isArray(parsed?.Answer) ? parsed.Answer : [];
          for (const rec of answers) {
            const candidate = String(rec?.data || '').trim();
            if (rec?.type === 1 && net.isIP(candidate) === 4 && !isReservedOrFakeIp(candidate)) {
              return settle(candidate);
            }
          }
        } catch (_) {}
        settle('');
      });
      res.on('error', () => settle(''));
    });
    req.on('error', () => settle(''));
  });
}

async function resolveSafeIp(hostname, remainingMs, forceDoh) {
  const host = String(hostname || '').trim().toLowerCase();
  if (!isPublicHostname(host)) return '';
  const hit = dohCache.get(host);
  if (hit && hit.expiresAt > Date.now()) return hit.ip;

  if (!forceDoh) {
    const systemHealthy = await new Promise(resolve => {
      dns.lookup(host, { all: true }, (err, records) => {
        if (err || !Array.isArray(records) || records.length === 0) return resolve(false);
        resolve(records.some(r => r && !isReservedOrFakeIp(r.address)));
      });
    });
    if (systemHealthy) return '';
  }

  if (remainingMs < 400) return '';
  for (const base of DOH_RESOLVERS) {
    const ip = await fetchDohRecord(base + encodeURIComponent(host), Math.min(1400, remainingMs));
    if (ip) {
      if (dohCache.size >= DOH_CACHE_LIMIT) {
        dohCache.delete(dohCache.keys().next().value);
      }
      dohCache.set(host, { ip, expiresAt: Date.now() + DOH_CACHE_TTL_MS });
      return ip;
    }
  }
  return '';
}

function decodeBodyText(bytes, charset) {
  const key = charset.trim().toLowerCase().replace(/[-_]/g, '');
  if (GBK_ALIASES.has(key)) return iconv.decode(bytes, 'gbk');
  if (key === 'gb18030') return iconv.decode(bytes, 'gb18030');
  if (BIG5_ALIASES.has(key)) return iconv.decode(bytes, 'big5');
  return new TextDecoder(charset).decode(bytes);
}

/**
 * Per-worker isolated HTTP client bridged over SharedArrayBuffer + Atomics.
 */
class SourceHttp {
  constructor(manifest) {
    this.manifest = manifest;
    this.active = new Map();
    this.closed = false;
  }

  cancel(reqId) {
    const slot = this.active.get(reqId);
    if (!slot) return;
    this.active.delete(reqId);
    clearTimeout(slot.timer);
    slot.request?.destroy();
    slot.response?.destroy();
    slot.stream?.destroy();
  }

  close() {
    this.closed = true;
    for (const reqId of Array.from(this.active.keys())) {
      this.cancel(reqId);
    }
  }

  receive(msg) {
    if (msg.kind === 'cancel') return this.cancel(msg.id);
    if (msg.kind !== 'http' || this.closed) return;

    const { id, buffer } = msg;
    if (
      !Number.isSafeInteger(id) ||
      !(buffer instanceof SharedArrayBuffer) ||
      buffer.byteLength !== MAX_RESULT + 16 ||
      this.active.has(id)
    ) {
      return;
    }

    const slot = { request: null, response: null, stream: null, timer: null };
    this.active.set(id, slot);

    const writeReply = (payload, isError = false) => {
      if (this.active.get(id) !== slot) return;
      this.active.delete(id);
      clearTimeout(slot.timer);
      let encoded = Buffer.from(JSON.stringify(payload));
      if (encoded.length > MAX_RESULT) {
        isError = true;
        encoded = Buffer.from('{"error":"drpy_http_response_too_large"}');
      }
      Buffer.from(buffer, 16, encoded.length).set(encoded);
      const header = new Int32Array(buffer, 0, 4);
      Atomics.store(header, 1, encoded.length);
      Atomics.store(header, 0, isError ? 2 : 1);
      Atomics.notify(header, 0);
    };

    const failWith = code => {
      writeReply({ error: code }, true);
      slot.request?.destroy();
      slot.response?.destroy();
      slot.stream?.destroy();
    };

    try {
      const opts = msg.options || {};
      const budgetMs = Number(msg.deadline) - Date.now();
      const timeoutMs = Math.min(
        Math.max(Number(opts.timeout) || this.manifest.requestTimeoutMs, 100),
        15000,
        budgetMs
      );
      if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) throw Error('drpy_http_timeout');
      slot.timer = setTimeout(() => failWith('drpy_http_timeout'), timeoutMs);

      const initialUrl = new URL(msg.url, this.manifest.origin);
      const rawHeaders = Object.create(null);
      if (initialUrl.origin === new URL(this.manifest.origin).origin) {
        Object.assign(rawHeaders, this.manifest.headers);
      }
      if (opts.headers && typeof opts.headers === 'object' && !Array.isArray(opts.headers)) {
        Object.assign(rawHeaders, opts.headers);
      }

      const headers = Object.create(null);
      for (const [k, v] of Object.entries(rawHeaders)) {
        if (
          !/^[!#$%&'*+.^_`|~0-9a-z-]+$/i.test(k) ||
          typeof v !== 'string' ||
          /[\r\n\0]/.test(v) ||
          v.length > 8192
        ) {
          throw Error('drpy_http_headers');
        }
        if (!/^(host|connection|content-length|transfer-encoding|accept-encoding)$/i.test(k)) {
          headers[k.toLowerCase()] = v;
        }
      }
      headers['accept-encoding'] = 'gzip, deflate';

      if (initialUrl.username || initialUrl.password) {
        if (!headers.authorization) {
          const creds = decodeURIComponent(initialUrl.username) + ':' + decodeURIComponent(initialUrl.password);
          headers.authorization = 'Basic ' + Buffer.from(creds).toString('base64');
        }
        initialUrl.username = '';
        initialUrl.password = '';
      }

      let method = String(opts.method || 'GET').toUpperCase();
      if (!ALLOWED_METHODS.has(method)) throw Error('drpy_http_method');

      let body = opts.body ?? opts.data;
      if (body != null && typeof body !== 'string') body = JSON.stringify(body);
      let bodyBytes = body != null && method !== 'GET' && method !== 'HEAD' ? Buffer.from(body, 'utf8') : null;
      if (bodyBytes && bodyBytes.length > MAX_RESULT) throw Error('drpy_http_body_too_large');
      if (bodyBytes) headers['content-length'] = String(bodyBytes.length);

      const dispatch = async (targetUrl, hopCount, usedDohFallback = false) => {
        if (this.active.get(id) !== slot) return;
        if (targetUrl.protocol !== 'http:' && targetUrl.protocol !== 'https:') {
          return failWith('drpy_http_protocol');
        }
        if (targetUrl.username || targetUrl.password) {
          return failWith('drpy_redirect_credentials');
        }

        let pinnedIp = '';
        if (isPublicHostname(targetUrl.hostname)) {
          pinnedIp = await resolveSafeIp(targetUrl.hostname, Number(msg.deadline) - Date.now(), usedDohFallback);
          if (this.active.get(id) !== slot) return;
        }

        let redirected = false;
        let headersReceived = false;
        const reqOpts = { method, headers };
        if (pinnedIp) {
          reqOpts.lookup = (_host, lookupOpts, cb) =>
            lookupOpts && lookupOpts.all
              ? cb(null, [{ address: pinnedIp, family: 4 }])
              : cb(null, pinnedIp, 4);
        }

        const transport = targetUrl.protocol === 'https:' ? https : http;
        const clientReq = transport.request(targetUrl, reqOpts, res => {
          headersReceived = true;
          slot.response = res;
          res.on('error', () => {
            if (!redirected) failWith('drpy_http_response_failed');
          });

          if (
            REDIRECT_STATUSES.has(res.statusCode) &&
            res.headers.location &&
            opts.redirect !== 0 &&
            opts.redirect !== false
          ) {
            redirected = true;
            res.resume();
            if (hopCount >= 5) return failWith('drpy_http_redirect_limit');
            let nextUrl;
            try {
              nextUrl = new URL(res.headers.location, targetUrl);
            } catch (_) {
              return failWith('drpy_http_redirect');
            }
            if (nextUrl.origin !== targetUrl.origin) {
              delete headers.authorization;
              delete headers.cookie;
              delete headers.cookie2;
              delete headers['proxy-authorization'];
            }
            if (
              (res.statusCode === 303 && method !== 'HEAD') ||
              ((res.statusCode === 301 || res.statusCode === 302) && method === 'POST')
            ) {
              method = 'GET';
              body = null;
              bodyBytes = null;
              delete headers['content-type'];
              delete headers['content-length'];
            }
            return dispatch(nextUrl, hopCount + 1, false);
          }

          let stream = res;
          const enc = String(res.headers['content-encoding'] || '').toLowerCase();
          if (enc === 'gzip') stream = res.pipe(zlib.createGunzip());
          else if (enc === 'deflate') stream = res.pipe(zlib.createInflate());
          else if (enc === 'br') stream = res.pipe(zlib.createBrotliDecompress());
          slot.stream = stream;

          let received = 0;
          const chunks = [];
          stream.on('data', chunk => {
            received += chunk.length;
            if (received > MAX_RESULT) failWith('drpy_http_response_too_large');
            else chunks.push(chunk);
          });
          stream.on('error', () => failWith('drpy_http_response_failed'));
          stream.on('end', () => {
            try {
              const rawBytes = Buffer.concat(chunks);
              const flatHeaders = Object.fromEntries(
                Object.entries(res.headers).map(([k, v]) => [k, Array.isArray(v) ? v.join('\n') : String(v ?? '')])
              );
              const headerCharset = /charset\s*=\s*["']?([^;\s"']+)/i.exec(
                String(res.headers['content-type'] || '')
              )?.[1];
              const charset = String(opts.encoding || headerCharset || msg.sourceEncoding || 'utf-8');
              const content = opts.buffer === 2 ? rawBytes.toString('base64') : decodeBodyText(rawBytes, charset);
              writeReply({ code: res.statusCode, content, headers: flatHeaders, url: targetUrl.href });
            } catch (_) {
              failWith('drpy_http_encoding');
            }
          });
        });

        slot.request = clientReq;
        clientReq.on('error', err => {
          if (redirected || this.active.get(id) !== slot) return;
          const errCode = String(err && err.code || '');
          if (
            !headersReceived &&
            !usedDohFallback &&
            !pinnedIp &&
            isPublicHostname(targetUrl.hostname) &&
            RETRYABLE_NET_CODES.has(errCode) &&
            Number(msg.deadline) - Date.now() > 1200
          ) {
            return dispatch(targetUrl, hopCount, true);
          }
          failWith('drpy_http_connection_failed');
        });
        if (bodyBytes) clientReq.write(bodyBytes);
        clientReq.end();
      };

      dispatch(initialUrl, 0, false);
    } catch (err) {
      failWith(/^drpy_/.test(err.message) ? err.message : 'drpy_http_request');
    }
  }
}

module.exports = { SourceHttp };
