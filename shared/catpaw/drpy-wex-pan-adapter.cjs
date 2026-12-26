// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { WEX_ADAPTERS, VOD_WEX_ADAPTERS } = require('./drpy-wex-extractor.cjs');
const SUPPORTED_WEX_PAN = Object.freeze(WEX_ADAPTERS.filter(a => !VOD_WEX_ADAPTERS.includes(a)));

function installWexPanRuntime() {
  var ua = asText(cfg.userAgent || 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36');
  var SUPPORTED_CLOUD_RE = /^https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)\//i;
  var UNSUPPORTED_CLOUD_RE = /^https?:\/\/(?:(?:www\.)?(?:115\.com|115cdn\.com|anxia\.com)|(?:www\.)?(?:123pan\.com|123pan\.cn|123684\.com|123865\.com|123912\.com)|cloud\.189\.cn|caiyun\.139\.com|pan\.xunlei\.com)\//i;
  var PWD_EXTRACT_RE = /(?:提取码|访问码|密码|pwd|password|pass|code)[:：\s=]*([A-Za-z0-9]{4,8})/i;
  var PWD_QUERY_RE = /[?&](?:pwd|password|pass)=/i;
  var ARCHIVE_EXT_RE = /\.(?:zip|rar|7z|tar|gz)(?:\b|$)/i;
  var MEDIA_EXT_RE = /\.(?:mkv|mp4|ts|m3u8|mov|avi|flv|iso|m2ts)(?:\b|$)/i;
  var lastSoftChallenge = false;
  var remoteCfgCache = null;
  var remoteCfgAttemptAt = 0;

  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }
  function isPlainObject(val) {
    return Boolean(val) && typeof val === 'object' && !Array.isArray(val);
  }
  function asText(val) {
    return val === undefined || val === null || val === 'null' ? '' : String(val);
  }
  function cleanText(val) {
    return asText(val)
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"')
      .replace(/&amp;/g, '&')
      .replace(/&nbsp;/g, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }
  function normalizeDetailTitle(raw) {
    var s = cleanText(raw);
    if (!s) return '';
    return s.replace(/[\s·\-—:：]*(?:更新至|更至|更新到|连载至|全\s*\d+\s*[集期话篇章]|共\s*\d+\s*[集期话篇章]|已完结|完结).*$/, '').trim() || s;
  }
  function detectChallenge(body, status) {
    var text = asText(body);
    if (!text) return false;
    if (/(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|<title>\s*Just a moment\.\.\.\s*<\/title>|Attention Required!\s*\|\s*Cloudflare|Checking your browser|正在验证您的浏览器|系统安全验证|verify you are human|请完成滑块验证|verifySlider|验证码不正确)/i.test(text)) {
      return true;
    }
    var statusNum = Number(status) || 0;
    var blocked = statusNum === 401 || statusNum === 403 || statusNum === 429 || statusNum === 503;
    var hasKnownContent = /(?:\/voddetail\/|\/vodplay\/|\/vod\/detail\/|\/vod\/type\/id\/|\/vod\/show\/id\/|\/vodshow\/|module-item|module-search|vod-item|vodlist|myui-vodlist|stui-vodlist|video-info|content-list|posts-item|"vod_id"\s*:|"code"\s*:\s*1\b[\s\S]{0,160}"list"\s*:\s*\[|<title>[^<]*搜索结果|pan\.quark\.cn|drive\.uc\.cn|pan\.baidu\.com|aliyundrive\.com|alipan\.com)/i.test(text);
    if (!blocked && (text.length >= 24000 || hasKnownContent)) return false;
    return /(?:challenges\.cloudflare\.com|cf-turnstile|人机验证)/i.test(text) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(text);
  }
  function isDeadMirror(body) {
    var head = asText(body).slice(0, 4096);
    return /<title>\s*(?:再见[，,\s]*我们跑路了|网站已关闭|站点已关闭|Welcome to nginx!|404 Not Found)\s*<\/title>/i.test(head);
  }
  function resolveEndpoint(rawUrl, baseUrl) {
    var val = asText(rawUrl).trim();
    if (!val || val.length > 8192 || /[\x00-\x20\x7f\\]/.test(val)) abort('drpy_media_protocol');
    if (val.indexOf('//') === 0) val = 'https:' + val;
    var resolved;
    try { resolved = joinUrl(baseUrl || (cfg.origin + '/'), val); } catch (_) { abort('drpy_media_protocol'); }
    var parts = /^(https?):\/\/([^/?#@]+)([^#]*)$/i.exec(resolved);
    if (!parts) abort('drpy_media_protocol');
    return {
      url: resolved,
      origin: parts[1].toLowerCase() + '://' + parts[2].toLowerCase(),
      path: parts[3] || '/'
    };
  }
  function sanitizePoster(rawUrl, baseUrl) {
    var cand = asText(rawUrl).trim();
    if (!cand || /(?:^data:|\/(?:loading|lazyload|load|nopic|no-pic|default_pic|blank|none)\.(?:gif|png|jpe?g|webp|svg)(?:[?#]|$))/i.test(cand)) return '';
    if (cand.indexOf('//') === 0) cand = 'https:' + cand;
    try {
      var resolved = joinUrl(baseUrl || (cfg.origin + '/'), cand);
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(resolved) && !/[\x00-\x20\x7f\\]/.test(resolved) ? resolved : '';
    } catch (_) {
      return '';
    }
  }
  function sanitizeHeaders(raw) {
    var out = {};
    if (!isPlainObject(raw)) return out;
    Object.keys(raw).forEach(function (key) {
      var k = asText(key).trim();
      var v = asText(raw[key]).replace(/[\r\n\0]/g, '').trim();
      if (k && v) out[k] = v;
    });
    return out;
  }
  function utf8ToB64(input) {
    return CryptoJS.enc.Base64.stringify(CryptoJS.enc.Utf8.parse(asText(input)));
  }
  function b64ToUtf8(encoded) {
    var norm = asText(encoded).trim().replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    return CryptoJS.enc.Base64.parse(norm).toString(CryptoJS.enc.Utf8);
  }
  function aesCbcDecrypt(cipherB64, keyStr, ivStr) {
    var norm = asText(cipherB64).trim().replace(/\\/g, '').replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    var algo = keyStr.length > 16 ? 'aes-256-cbc' : 'aes-128-cbc';
    var out = nodeCipher('decrypt', algo, utf8ToB64(keyStr), utf8ToB64(ivStr), norm, '');
    return b64ToUtf8(out.data);
  }
  function randomHex(length) {
    var buf = new Uint8Array(Math.ceil(length / 2));
    crypto.getRandomValues(buf);
    var hex = '';
    for (var i = 0; i < buf.length; i++) hex += ('0' + buf[i].toString(16)).slice(-2);
    return hex.slice(0, length);
  }
  function decodeJson(raw) {
    var trimmed = asText(raw).replace(/^\uFEFF/, '').trim();
    if (!trimmed) return null;
    try { return JSON.parse(trimmed); } catch (_) { return null; }
  }
  function requestHttp(url, options) {
    var target = resolveEndpoint(url).url;
    var opts = Object.assign({ timeout: 10000 }, options || {});
    if (opts.headers) opts.headers = sanitizeHeaders(opts.headers);
    var res;
    try { res = req(target, opts); }
    catch (err) { abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable'); }
    var body = res && typeof res.content === 'string' ? res.content : '';
    var code = (res && res.code) || 0;
    if (detectChallenge(body, code)) abort('drpy_verification_required');
    return { body: body, headers: (res && res.headers) || {}, code: code };
  }
  function requestSoft(url, options) {
    lastSoftChallenge = false;
    try {
      var target = resolveEndpoint(url).url;
      var opts = Object.assign({ timeout: 6000 }, options || {});
      if (opts.headers) opts.headers = sanitizeHeaders(opts.headers);
      var res = req(target, opts);
      if (!res || typeof res.content !== 'string') return null;
      var code = res.code || 0;
      if (detectChallenge(res.content, code)) {
        lastSoftChallenge = true;
        return null;
      }
      return { body: res.content, headers: res.headers || {}, code: code };
    } catch (_) {
      return null;
    }
  }
  function decryptRemotePayload(raw) {
    var s = asText(raw).replace(/^\uFEFF/, '').trim();
    if (!s) return '';
    if (/^[\{\[]|^https?:\/\//i.test(s)) return s;
    try {
      return aesCbcDecrypt(s, asText(cfg.remoteAesKey), asText(cfg.remoteAesIv)).replace(/^\uFEFF/, '').trim();
    } catch (_) {
      return '';
    }
  }
  function loadRemoteConfig() {
    if (remoteCfgCache && (asText(remoteCfgCache.siteUrl) || (isPlainObject(remoteCfgCache.siteConfig) && Object.keys(remoteCfgCache.siteConfig).length))) {
      return remoteCfgCache;
    }
    var stored = local.get('wex-remote', 'cfg_v1');
    if (isPlainObject(stored) && Number(stored.exp) > Date.now() && (asText(stored.siteUrl) || (isPlainObject(stored.siteConfig) && Object.keys(stored.siteConfig).length))) {
      remoteCfgCache = stored;
      return stored;
    }
    if (remoteCfgAttemptAt && Date.now() - remoteCfgAttemptAt < 8000) {
      return { siteUrl: '', mySiteUrl: '', siteConfig: {}, exp: 0 };
    }
    remoteCfgAttemptAt = Date.now();
    var startMs = Date.now();
    var hdrs = { 'User-Agent': asText(cfg.remoteUa || cfg.userAgent || 'Mozilla/5.0'), Accept: 'application/json,text/plain,*/*' };
    var siteUrl = '';
    var siteConfig = {};
    var itemUrls = [cfg.itemTxt0, cfg.itemTxt1, cfg.itemTxt2].map(asText).filter(Boolean);
    for (var i = 0; i < itemUrls.length; i++) {
      if (Date.now() - startMs > 8500) break;
      var ir = requestSoft(itemUrls[i], { headers: hdrs, timeout: 3500 });
      if (ir && ir.code >= 200 && ir.code < 300) {
        var itemObj = decodeJson(decryptRemotePayload(ir.body));
        if (isPlainObject(itemObj)) {
          var csUrl = asText(itemObj.config_site).trim();
          if (/^https?:\/\//i.test(csUrl) && Date.now() - startMs <= 8500) {
            var sr = requestSoft(csUrl, { headers: hdrs, timeout: 4000 });
            if (sr && sr.code >= 200 && sr.code < 300) {
              var sc = decodeJson(decryptRemotePayload(sr.body));
              if (isPlainObject(sc)) siteConfig = sc;
            }
          }
          break;
        }
      }
    }
    var result = {
      siteUrl: siteUrl,
      mySiteUrl: siteUrl ? (siteUrl + asText(cfg.mySiteSuffix)) : '',
      siteConfig: siteConfig,
      exp: Date.now() + 20 * 60 * 1000
    };
    if (siteUrl || Object.keys(siteConfig).length) {
      remoteCfgCache = result;
      local.set('wex-remote', 'cfg_v1', result);
    }
    return result;
  }
  function collectSiteHosts(siteKeys, fallbacks) {
    var list = [];
    function addHost(raw) {
      var v = asText(raw).trim().replace(/\/+$/, '');
      if (/^https?:\/\/[^/?#@]+$/i.test(v) && list.indexOf(v) < 0) list.push(v);
    }
    if (isPlainObject(cfg.ext)) {
      addHost(cfg.ext.site); addHost(cfg.ext.siteUrl); addHost(cfg.ext.host); addHost(cfg.ext.url);
    }
    if (/^https?:\/\//i.test(asText(cfg.extText))) {
      asText(cfg.extText).split(/[|,;\s]+/).forEach(addHost);
    }
    var keys = Array.isArray(siteKeys) ? siteKeys : (siteKeys ? [siteKeys] : []);
    if (keys.length && cfg.apiTxt0) {
      var rc = loadRemoteConfig();
      var sc = rc && isPlainObject(rc.siteConfig) ? rc.siteConfig : {};
      keys.forEach(function (k) {
        var entry = sc[k];
        if (Array.isArray(entry)) entry.forEach(addHost);
        else if (typeof entry === 'string') entry.split(/[|,;\s]+/).forEach(addHost);
      });
    }
    if (Array.isArray(fallbacks)) fallbacks.forEach(addHost);
    if (!list.length) addHost(cfg.origin);
    return list;
  }
  function expandWwwMirrors(hosts) {
    var primary = [];
    var secondary = [];
    var seen = Object.create(null);
    function pushUnique(target, h) {
      var v = asText(h).trim().replace(/\/+$/, '');
      if (/^https?:\/\/[^/?#@]+$/i.test(v) && !seen[v]) {
        seen[v] = 1;
        target.push(v);
      }
    }
    (Array.isArray(hosts) ? hosts : []).forEach(function (h) { pushUnique(primary, h); });
    (Array.isArray(hosts) ? hosts : []).forEach(function (h) {
      var m = /^(https?:)\/\/([^/?#:]+)(:\d+)?(?:[/?#]|$)/i.exec(asText(h).trim());
      if (!m) return;
      if (m[2].indexOf('www.') === 0) {
        pushUnique(secondary, m[1] + '//' + m[2].slice(4) + (m[3] || ''));
      } else if (!/^\d+\.\d+\.\d+\.\d+$/.test(m[2]) && m[2].indexOf(':') < 0 && m[2].split('.').length === 2) {
        pushUnique(secondary, m[1] + '//www.' + m[2] + (m[3] || ''));
      }
    });
    return primary.concat(secondary);
  }
  function createHostPool(siteKeys, fallbackHost) {
    var cachedHosts = null;
    var pool = {
      current: '',
      getHosts: function () {
        if (!cachedHosts || (!remoteCfgCache && cfg.apiTxt0)) {
          cachedHosts = expandWwwMirrors(collectSiteHosts(siteKeys, [fallbackHost]));
          if ((!pool.current || cachedHosts.indexOf(pool.current) < 0) && cachedHosts.length) {
            pool.current = cachedHosts[0];
          }
        }
        return cachedHosts;
      }
    };
    return pool;
  }
  function fetchFromPool(pool, pathOrUrl, options) {
    var hosts = pool.getHosts();
    var raw = asText(pathOrUrl).trim();
    var relPath = /^https?:\/\//i.test(raw)
      ? (raw.replace(/^https?:\/\/[^/?#]+/i, '').split('#')[0] || '/')
      : (raw.charAt(0) === '/' ? raw : ('/' + raw));
    var order = [];
    if (pool.current) order.push(pool.current);
    hosts.forEach(function (h) { if (order.indexOf(h) < 0) order.push(h); });
    var reqTimeout = (options && options.timeout) || 7500;
    var perHostCap = order.length > 2 ? 4500 : (order.length > 1 ? 5500 : 7500);
    var deadline = Date.now() + 12500;
    var sawChallenge = false;
    for (var i = 0; i < order.length; i++) {
      var remaining = deadline - Date.now();
      if (remaining < 900) break;
      var h = order[i];
      var target = (/^https?:\/\//i.test(raw) && i === 0 && raw.indexOf(h) === 0) ? raw : (h + relPath);
      var hdrs = Object.assign({ 'User-Agent': ua, Referer: h + '/' }, (options && options.headers) || {});
      var res = requestSoft(target, Object.assign({}, options || {}, { headers: hdrs, timeout: Math.min(reqTimeout, perHostCap, remaining) }));
      if (lastSoftChallenge) sawChallenge = true;
      if (res && res.code >= 200 && res.code < 400 && asText(res.body) && !isDeadMirror(res.body)) {
        pool.current = h;
        return { host: h, body: res.body, headers: res.headers, code: res.code };
      }
    }
    if (options && options.softFail) return null;
    abort(sawChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
  }

  function isSupportedCloud(u) { return SUPPORTED_CLOUD_RE.test(asText(u).trim()); }
  function isUnsupportedCloud(u) { return UNSUPPORTED_CLOUD_RE.test(asText(u).trim()); }
  function cloudProviderLabel(u) {
    var s = asText(u).toLowerCase();
    if (s.indexOf('pan.quark.cn') >= 0) return '夸克网盘';
    if (s.indexOf('drive.uc.cn') >= 0 || s.indexOf('fast.uc.cn') >= 0) return 'UC网盘';
    if (s.indexOf('pan.baidu.com') >= 0) return '百度网盘';
    if (s.indexOf('aliyundrive.com') >= 0 || s.indexOf('alipan.com') >= 0) return '阿里云盘';
    if (s.indexOf('115.com') >= 0 || s.indexOf('115cdn.com') >= 0 || s.indexOf('anxia.com') >= 0) return '115网盘';
    if (s.indexOf('123pan') >= 0 || s.indexOf('123684') >= 0 || s.indexOf('123865') >= 0 || s.indexOf('123912') >= 0) return '123云盘';
    if (s.indexOf('cloud.189.cn') >= 0) return '天翼云盘';
    if (s.indexOf('caiyun.139.com') >= 0) return '移动云盘';
    if (s.indexOf('pan.xunlei.com') >= 0) return '迅雷云盘';
    return '网盘分享';
  }
  function parseShareRaw(rawUrl) {
    var s = asText(rawUrl).trim().replace(/\\\//g, '/').replace(/&amp;/g, '&');
    if (/^https?%3A%2F%2F/i.test(s)) {
      try { s = decodeURIComponent(s); } catch (_) {}
    }
    var fm = /#(\/list\/share\/[^\s"'<>?&]+)/i.exec(s);
    var um = /(https?:\/\/[^\s"'<>#]+)/i.exec(s);
    return {
      raw: s,
      url: um ? um[1].replace(/[\\),.;]+$/, '') : '',
      frag: fm ? fm[1] : ''
    };
  }
  function buildMmShareUri(rawUrl, rawPwd) {
    var parsed = parseShareRaw(rawUrl);
    var u = parsed.url || parsed.raw;
    var pwd = asText(rawPwd).trim();
    if (!pwd) {
      var pm = PWD_EXTRACT_RE.exec(parsed.raw);
      if (pm) pwd = pm[1];
    }
    if (pwd && /^[A-Za-z0-9]{4,8}$/.test(pwd) && !PWD_QUERY_RE.test(u)) {
      u += (u.indexOf('?') >= 0 ? '&' : '?') + 'pwd=' + encodeURIComponent(pwd);
    }
    if (parsed.frag && u.indexOf('#') < 0) u += '#' + parsed.frag;
    return 'mmshare://' + u;
  }
  function extractSharesFromHtml(html) {
    var shares = [];
    var seen = Object.create(null);
    function add(rawU, pwd, label) {
      var parsed = parseShareRaw(rawU);
      if (!parsed.url || !isSupportedCloud(parsed.url)) return;
      var p = asText(pwd).trim();
      if (!p) {
        var pm = PWD_EXTRACT_RE.exec(parsed.raw);
        if (pm) p = pm[1];
      }
      var cleanLbl = cleanText(label || '');
      var fullUrl = parsed.frag ? (parsed.url + '#' + parsed.frag) : parsed.url;
      var key = parsed.url.split('?')[0] + (parsed.frag ? ('#' + parsed.frag) : '');
      var existing = seen[key];
      if (existing) {
        if (p && !existing.pwd && !PWD_QUERY_RE.test(existing.url)) existing.pwd = p;
        if (PWD_QUERY_RE.test(parsed.url) && !PWD_QUERY_RE.test(existing.url)) existing.url = fullUrl;
        if (cleanLbl && (!existing.label || /^https?:\/\//i.test(existing.label))) existing.label = cleanLbl;
        return;
      }
      var entry = { url: fullUrl, pwd: p, label: cleanLbl };
      seen[key] = entry;
      shares.push(entry);
    }

    var normalizedHtml = asText(html).replace(/\\\//g, '/');
    pdfa(html, '[data-clipboard-text], [data-copy]').forEach(function (node) {
      var attrM = /\bdata-(?:clipboard-text|copy)=["']([^"']+)["']/i.exec(node);
      var clip = (attrM && attrM[1]) || pdfh(node, '[data-clipboard-text]&&data-clipboard-text') || pdfh(node, '[data-copy]&&data-copy');
      var lbl = pdfh(node, 'h4&&Text') || pdfh(node, 'span&&Text') || cleanText(node);
      add(clip, '', lbl);
    });
    pdfa(html, 'a[href]').forEach(function (a) {
      var href = pdfh(a, 'a&&href');
      if (href) add(href, '', cleanText(a));
    });
    var encRe = /https?%3A%2F%2F(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)%2F[^\s"'<>&#]+/gi;
    var em;
    while ((em = encRe.exec(normalizedHtml)) !== null) {
      try { add(decodeURIComponent(em[0]), '', ''); } catch (_) {}
    }
    var rawRe = /https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)\/[^\s"'<>\\]+/gi;
    var rm;
    while ((rm = rawRe.exec(normalizedHtml)) !== null) {
      var ctx = normalizedHtml.slice(rm.index, Math.min(normalizedHtml.length, rm.index + 240));
      var pm = /(?:提取码|访问码|密码|pwd|password)[:：\s=]*([A-Za-z0-9]{4,8})/i.exec(ctx);
      add(rm[0], pm ? pm[1] : '', '');
    }
    if (!shares.length) {
      var unsupRe = /https?:\/\/(?:(?:www\.)?(?:115\.com|115cdn\.com|anxia\.com)|(?:www\.)?(?:123pan\.com|123pan\.cn|123684\.com|123865\.com|123912\.com)|cloud\.189\.cn|caiyun\.139\.com|pan\.xunlei\.com)\/s\/[^\s"'<>\\]+/gi;
      var um;
      var unsupSeen = Object.create(null);
      while ((um = unsupRe.exec(normalizedHtml)) !== null && shares.length < 2) {
        var uClean = um[0].replace(/[\\),.;]+$/, '');
        var uKey = uClean.split('?')[0];
        if (!unsupSeen[uKey]) {
          unsupSeen[uKey] = 1;
          shares.push({ url: uClean, pwd: '', label: '', unsupported: true });
        }
      }
    }
    return shares;
  }
  function buildShareTabs(shares) {
    var hasSupported = shares.some(function (s) { return s && isSupportedCloud(s.url); });
    var buckets = Object.create(null);
    var order = [];
    var seenMm = Object.create(null);
    shares.forEach(function (item) {
      var u = asText(item && item.url).trim();
      if (!u) return;
      if (hasSupported ? !isSupportedCloud(u) : (!isSupportedCloud(u) && !isUnsupportedCloud(u))) return;
      var mm = buildMmShareUri(u, item.pwd);
      if (seenMm[mm]) return;
      seenMm[mm] = true;
      var prov = cloudProviderLabel(u);
      if (!buckets[prov]) { buckets[prov] = []; order.push(prov); }
      var lbl = cleanText(item.label || '').replace(/[$#]/g, ' ').trim();
      if (!lbl || lbl.length > 60 || /^https?:\/\//i.test(lbl)) lbl = '分享' + (buckets[prov].length + 1);
      buckets[prov].push(lbl + '$' + mm);
    });
    var froms = [];
    var urls = [];
    order.forEach(function (prov) {
      var items = buckets[prov];
      if (items.length === 1) {
        froms.push(prov);
        urls.push(items[0]);
      } else {
        items.forEach(function (val, idx) {
          froms.push(prov + ' ' + (idx + 1));
          urls.push(val);
        });
      }
    });
    return { froms: froms, urls: urls };
  }
  function packPanId(obj) { return 'pan1:' + utf8ToB64(JSON.stringify(obj)); }
  function unpackPanId(raw) {
    var s = asText(raw).trim();
    if (s.indexOf('pan1:') === 0) {
      var parsed = decodeJson(b64ToUtf8(s.slice(5)));
      if (isPlainObject(parsed)) return parsed;
    }
    return { title: '网盘资源', url: s, pwd: '' };
  }
  function playMmShare(flag, id) {
    var s = asText(id).trim();
    if (s.indexOf('mmshare://') === 0) return { parse: 0, url: s };
    if (isSupportedCloud(s)) return { parse: 0, url: buildMmShareUri(s, '') };
    abort('drpy_media_unresolved');
  }

  function installMacCmsPan() {
    var siteKeys = cfg.adapter === 'wexzhizhen-v1'
      ? [asText(cfg.siteKey), 'shayang', 'kuaiying']
      : (cfg.adapter === 'wexxiaopan-v1' ? [asText(cfg.siteKey), 'shayang'] : [asText(cfg.siteKey)]);
    var pool = createHostPool(siteKeys, cfg.defaultHost);
    var cachedRootHtml = '';
    var cachedRootAt = 0;

    function fetchHtml(path) {
      if (path === '/' && cachedRootHtml && Date.now() - cachedRootAt < 30000) return cachedRootHtml;
      var res = fetchFromPool(pool, path, { timeout: 8500 });
      if (path === '/') {
        cachedRootHtml = res.body;
        cachedRootAt = Date.now();
      }
      return res.body;
    }
    function normalizeDetailHref(rawHref) {
      var h = asText(rawHref).trim();
      if (!h) return '';
      var m1 = /^(https?:\/\/[^/?#]+)?(\/index\.php)?\/vod\/play\/id\/(\d+)\b[^"'?#]*/i.exec(h);
      if (m1) return (m1[1] || '') + (m1[2] || '/index.php') + '/vod/detail/id/' + m1[3] + '.html';
      var m2 = /^(https?:\/\/[^/?#]+)?(\/index\.php)?\/vodplay\/(\d+)-\d+-\d+\.html\b/i.exec(h);
      if (m2) return (m2[1] || '') + (m2[2] || '') + '/voddetail/' + m2[3] + '.html';
      return h;
    }
    function parseCardsFast(html) {
      var out = [];
      var seen = Object.create(null);
      var re = /<a[^>]+href=["']([^"']*\/(?:(?:index\.php\/)?vod\/detail\/(?:id\/)?|voddetail\/)[^"']+)["'][^>]*>([\s\S]{1,1200}?)<\/a>/gi;
      var m;
      while ((m = re.exec(html)) !== null && out.length < 80) {
        var href = m[1];
        if (!href || seen[href]) continue;
        var inner = m[2];
        var tM = /\btitle=["']([^"']+)["']/i.exec(m[0]) || /\balt=["']([^"']+)["']/i.exec(inner);
        var name = cleanText((tM && tM[1]) || inner);
        if (!name || name.length > 80) continue;
        seen[href] = true;
        var pM = /(?:data-original|data-src|src)=["']([^"']+)["']/i.exec(inner);
        if (!pM) {
          var ctx = html.slice(Math.max(0, m.index - 700), Math.min(html.length, m.index + m[0].length + 700));
          pM = /(?:data-original|data-src|src)=["']([^"']+)["']/i.exec(ctx);
        }
        var rM = /class=["'][^"']*(?:module-item-text|video-serial|pic-text)[^"']*["'][^>]*>([\s\S]*?)<\//i.exec(inner);
        out.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster((pM && pM[1]) || '', pool.current + '/'),
          vod_remarks: cleanText((rM && rM[1]) || '')
        });
      }
      return out;
    }
    function parseCards(html) {
      var text = asText(html);
      if (text.length > 150000) {
        var fast = parseCardsFast(text);
        if (fast.length) return fast;
      }
      var cards = pdfa(text, '.module-search-item, .module-item');
      var out = [];
      var seen = Object.create(null);
      cards.forEach(function (c) {
        var rawHref = pdfh(c, 'a[href*="/vod/detail/"]&&href') ||
          pdfh(c, 'a[href*="/voddetail/"]&&href') ||
          pdfh(c, '.video-info-header h3 a&&href') ||
          pdfh(c, 'h3 a&&href') ||
          pdfh(c, '.module-item-pic a&&href') ||
          pdfh(c, '.module-item-title a&&href') ||
          pdfh(c, 'a&&href');
        var href = normalizeDetailHref(rawHref);
        if (!href || seen[href]) return;
        var name = cleanText(
          pdfh(c, '.video-info-header h3 a&&Text') ||
          pdfh(c, 'h3 a&&Text') ||
          pdfh(c, '.module-item-title a&&Text') ||
          pdfh(c, '.module-item-title&&Text') ||
          pdfh(c, 'a[href*="/vod/detail/"]&&title') ||
          pdfh(c, 'a[href*="/voddetail/"]&&title') ||
          pdfh(c, 'img&&alt') ||
          pdfh(c, 'a&&title')
        ).replace(/^(?:立刻播放|立即播放)\s*/, '').trim();
        if (!name) return;
        seen[href] = true;
        out.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(c, 'img&&data-src') || pdfh(c, 'img&&data-original') || pdfh(c, 'img&&src'), pool.current + '/'),
          vod_remarks: cleanText(pdfh(c, '.video-serial&&Text') || pdfh(c, '.module-item-note&&Text') || pdfh(c, '.module-item-text&&Text'))
        });
      });
      return out;
    }

    __drpy.home = function () {
      if (cfg.adapter === 'wexwogg-v1') {
        return {
          class: [
            { type_id: '1', type_name: '玩偶电影' }, { type_id: '2', type_name: '玩偶剧集' },
            { type_id: '3', type_name: '玩偶动漫' }, { type_id: '4', type_name: '玩偶综艺' },
            { type_id: '44', type_name: '臻彩视界' }, { type_id: '6', type_name: '玩偶短剧' }
          ],
          filters: {}
        };
      }
      var html = fetchHtml('/');
      var head = html.slice(0, 120000);
      var classes = [];
      var seen = Object.create(null);
      var navRe = /<a[^>]+href=["']([^"']*(?:\/vod\/type\/id\/|\/vod\/show\/id\/|\/vodshow\/)[^"']*)["'][^>]*>([\s\S]{1,120}?)<\/a>/gi;
      var m;
      while ((m = navRe.exec(head)) !== null) {
        var mId = /(?:\/id\/|\/vodshow\/)(\d+)/i.exec(m[1]);
        var nm = cleanText(m[2]);
        if (mId && nm && nm.length <= 10 && !seen[mId[1]]) {
          seen[mId[1]] = true;
          classes.push({ type_id: mId[1], type_name: nm });
        }
      }
      if (!classes.length) {
        pdfa(html, 'a[href*="/vod/type/id/"], a[href*="/vod/show/id/"], a[href*="/vodshow/"]').forEach(function (a) {
          var idM = /(?:\/id\/|\/vodshow\/)(\d+)/i.exec(pdfh(a, 'a&&href'));
          var nm = cleanText(a);
          if (idM && nm && nm.length <= 10 && !seen[idM[1]]) {
            seen[idM[1]] = true;
            classes.push({ type_id: idM[1], type_name: nm });
          }
        });
      }
      if (!classes.length) {
        classes = [
          { type_id: '1', type_name: '电影' }, { type_id: '2', type_name: '剧集' },
          { type_id: '3', type_name: '动漫' }, { type_id: '4', type_name: '综艺' }
        ];
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () { return { list: parseCards(fetchHtml('/')) }; };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isPlainObject(extend) ? extend : {};
      var cid = asText(ext.cateId || tid);
      var path;
      if (cfg.adapter === 'wexwogg-v1') {
        path = '/index.php/vodshow/' + cid + '-' + asText(ext.area) + '-' + asText(ext.by || 'time') + '-' + asText(ext.class) + '-' + asText(ext.lang) + '----' + page + '---' + asText(ext.year) + '.html';
      } else {
        path = '/index.php/vod/show';
        if (asText(ext.area)) path += '/area/' + encodeURIComponent(asText(ext.area));
        if (asText(ext.by)) path += '/by/' + encodeURIComponent(asText(ext.by));
        if (asText(ext.class)) path += '/class/' + encodeURIComponent(asText(ext.class));
        path += '/id/' + encodeURIComponent(cid) + '/page/' + page;
        if (asText(ext.year)) path += '/year/' + encodeURIComponent(asText(ext.year));
        path += '.html';
      }
      var list = parseCards(fetchHtml(path));
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      pool.getHosts();
      if (page === 1 && cfg.adapter !== 'wexwogg-v1') {
        var sug = fetchFromPool(pool, '/index.php/ajax/suggest?mid=1&wd=' + encodeURIComponent(kw) + '&limit=50', { timeout: 5500, softFail: true });
        var sj = sug ? decodeJson(sug.body) : null;
        if (isPlainObject(sj) && Array.isArray(sj.list) && sj.list.length) {
          var sList = sj.list.map(function (it) {
            if (!isPlainObject(it) || !it.id || !it.name) return null;
            return {
              vod_id: '/index.php/vod/detail/id/' + it.id + '.html',
              vod_name: asText(it.name),
              vod_pic: sanitizePoster(it.pic, (sug.host || pool.current) + '/'),
              vod_remarks: ''
            };
          }).filter(Boolean);
          if (sList.length) return { page: 1, pagecount: 1, limit: 50, total: sList.length, list: sList };
        }
      }
      var encKw = encodeURIComponent(kw);
      var paths = cfg.adapter === 'wexwogg-v1'
        ? (page === 1
            ? ['/vodsearch/-------------.html?wd=' + encKw, '/index.php/vodsearch/-------------.html?wd=' + encKw, '/index.php/vodsearch/' + encKw + '----------' + page + '---.html']
            : ['/index.php/vodsearch/' + encKw + '----------' + page + '---.html'])
        : (page === 1
            ? ['/vodsearch/-------------.html?wd=' + encKw, '/index.php/vod/search/page/' + page + '/wd/' + encKw + '.html', '/index.php/vodsearch/' + encKw + '----------' + page + '---.html']
            : ['/index.php/vod/search/page/' + page + '/wd/' + encKw + '.html', '/index.php/vodsearch/' + encKw + '----------' + page + '---.html']);
      var list = [];
      for (var i = 0; i < paths.length && !list.length; i++) {
        var sr = fetchFromPool(pool, paths[i], { timeout: 8500, softFail: i < paths.length - 1 });
        if (sr && asText(sr.body)) {
          list = parseCards(sr.body);
          if (list.length || /<title>[^<]*搜索/i.test(sr.body)) break;
        }
      }
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var raw = asText(vid).trim();
      var vPath = /^\d+$/.test(raw) ? ('/index.php/vod/detail/id/' + raw + '.html') : normalizeDetailHref(raw);
      var html = fetchHtml(vPath);
      var tabs = buildShareTabs(extractSharesFromHtml(html));
      return {
        list: [{
          vod_id: vPath || raw,
          vod_name: normalizeDetailTitle(
            pdfh(html, 'h1.page-title--span--small--em&&Text') ||
            pdfh(html, '.video-info-header h1--span--small--em&&Text') ||
            pdfh(html, 'h1--span--small--em&&Text') ||
            pdfh(html, 'h1.page-title&&Text') ||
            pdfh(html, '.video-info-header h1&&Text') ||
            pdfh(html, 'h1&&Text')
          ),
          vod_pic: sanitizePoster(
            pdfh(html, '.module-item-pic img&&data-original') ||
            pdfh(html, '.module-item-pic img&&data-src') ||
            pdfh(html, '.module-item-pic img&&src') ||
            pdfh(html, '.detail-poster img&&data-original') ||
            pdfh(html, '.detail-poster img&&data-src') ||
            pdfh(html, '.detail-poster img&&src') ||
            pdfh(html, '.vod-pic img&&data-original') ||
            pdfh(html, '.vod-pic img&&data-src') ||
            pdfh(html, '.vod-pic img&&src') ||
            pdfh(html, 'meta[property="og:image"]&&content'),
            pool.current + '/'
          ),
          vod_content: cleanText(pdfh(html, '.video-info-content&&Text') || pdfh(html, '.vod_content&&Text')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installJutou() {
    var pool = createHostPool(asText(cfg.siteKey || 'jutou'), cfg.defaultHost);
    function parseCards(html, host) {
      var base = (host || pool.current) + '/';
      var out = [];
      var seen = Object.create(null);
      pdfa(html, 'main ul li, .post-list li, ul li').forEach(function (r) {
        var href = pdfh(r, 'div.a a&&href') || pdfh(r, 'h2 a&&href') || pdfh(r, 'a&&href');
        var name = cleanText(pdfh(r, 'div.a a&&Text') || pdfh(r, 'h2 a&&Text') || pdfh(r, 'a&&title'));
        if (!href || !name || seen[href] || /\/(?:ju|mv|dm|zy|wj|rh|ym|search)(?:_|\b|\/)/i.test(href)) return;
        seen[href] = true;
        out.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(r, 'img&&data-src') || pdfh(r, 'img&&src'), base),
          vod_remarks: ''
        });
      });
      return out;
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: 'ju', type_name: '国剧' }, { type_id: 'mv', type_name: '电影' },
          { type_id: 'dm', type_name: '动漫' }, { type_id: 'zy', type_name: '综艺' },
          { type_id: 'wj', type_name: '外剧' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var res = fetchFromPool(pool, '/');
      return { list: parseCards(res.body, res.host) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, page > 1 ? ('/' + asText(tid) + '_' + page + '/') : ('/' + asText(tid) + '/'));
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, '/search/?keyword=' + encodeURIComponent(kw) + '&page=' + page);
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var res = fetchFromPool(pool, asText(vid));
      var tabs = buildShareTabs(extractSharesFromHtml(res.body));
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeDetailTitle(pdfh(res.body, 'main article h1--span--small--em&&Text') || pdfh(res.body, 'main article h1&&Text') || pdfh(res.body, 'h1&&Text')),
          vod_pic: sanitizePoster(pdfh(res.body, 'article img&&data-original') || pdfh(res.body, 'article img&&data-src') || pdfh(res.body, 'article img&&src') || pdfh(res.body, 'meta[property="og:image"]&&content'), res.host + '/'),
          vod_content: cleanText(pdfh(res.body, 'article p&&Text')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installZhinan() {
    var pool = createHostPool('', cfg.defaultHost);
    function parseCards(html, host) {
      var base = (host || pool.current) + '/';
      return pdfa(html, '.posts-item.book-item, article.posts-item').map(function (r) {
        var href = pdfh(r, '.item-header a&&href') || pdfh(r, 'h3 a&&href') || pdfh(r, 'a&&href');
        var name = cleanText(pdfh(r, 'h3 a&&Text') || pdfh(r, 'h2 a&&Text') || pdfh(r, 'a&&title'));
        if (!href || !name) return null;
        return {
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(r, 'img&&data-src') || pdfh(r, 'img&&src'), base),
          vod_remarks: ''
        };
      }).filter(Boolean);
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: '/books/juji', type_name: '剧集' },
          { type_id: '/books/dianying', type_name: '电影' },
          { type_id: '/books/zuixin', type_name: '最新' },
          { type_id: '/books/top250', type_name: 'Top250' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var res = fetchFromPool(pool, '/books/zuixin');
      return { list: parseCards(res.body, res.host) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, page > 1 ? (asText(tid) + '/page/' + page) : asText(tid));
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, (page > 1 ? ('/page/' + page) : '') + '/?post_type=book&s=' + encodeURIComponent(kw));
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var res = fetchFromPool(pool, asText(vid));
      var tabs = buildShareTabs(extractSharesFromHtml(res.body));
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeDetailTitle(pdfh(res.body, 'h1--span--small--em&&Text') || pdfh(res.body, 'h1&&Text') || pdfh(res.body, 'title&&Text')),
          vod_pic: sanitizePoster(pdfh(res.body, '.book-cover img&&data-src') || pdfh(res.body, '.book-cover img&&src'), res.host + '/'),
          vod_content: cleanText(pdfh(res.body, '.post-content&&Text')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installWoniu() {
    var pool = createHostPool(asText(cfg.siteKey || 'woniu4k'), cfg.defaultHost);
    function parseCards(html, host) {
      var base = (host || pool.current) + '/';
      var out = [];
      var seen = Object.create(null);
      var re = /<a[^>]+href=["']([^"']*\/voddetail\/[^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
      var m;
      while ((m = re.exec(html)) !== null) {
        var href = m[1];
        if (seen[href]) continue;
        var title = cleanText((/title=["']([^"']+)["']/i.exec(m[0]) || /alt=["']([^"']+)["']/i.exec(m[2]) || [])[1] || m[2]);
        if (!title) continue;
        seen[href] = true;
        var pic = (/(?:data-original|data-src|src)=["']([^"']+)["']/i.exec(m[2]) || [])[1] || '';
        out.push({ vod_id: href, vod_name: title, vod_pic: sanitizePoster(pic, base), vod_remarks: '' });
      }
      return out;
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' }, { type_id: '2', type_name: '连续剧' },
          { type_id: '3', type_name: '综艺' }, { type_id: '4', type_name: '动漫' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var res = fetchFromPool(pool, '/');
      return { list: parseCards(res.body, res.host) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, page > 1 ? ('/vodtype/' + asText(tid) + '-' + page + '/') : ('/vodtype/' + asText(tid) + '/'));
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, '/vodsearch/' + encodeURIComponent(kw) + '----------' + page + '---/');
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var res = fetchFromPool(pool, asText(vid));
      var html = res.body;
      var tabs = buildShareTabs(extractSharesFromHtml(html));
      if (!tabs.urls.length && /(?:pan-lock-box|网盘资源已锁定|登录后可查看完整网盘链接)/.test(html)) {
        abort('drpy_authentication_required');
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeDetailTitle(pdfh(html, '.premium-title--span--small--em&&Text') || pdfh(html, 'h1--span--small--em&&Text') || pdfh(html, '.premium-title&&Text') || pdfh(html, 'h1&&Text') || pdfh(html, 'title&&Text')),
          vod_pic: sanitizePoster(
            pdfh(html, '.premium-poster img&&data-original') ||
            pdfh(html, '.premium-poster img&&data-src') ||
            pdfh(html, '.premium-poster img&&src') ||
            pdfh(html, '.vod-pic img&&data-original') ||
            pdfh(html, '.vod-pic img&&data-src') ||
            pdfh(html, '.vod-pic img&&src') ||
            pdfh(html, 'meta[property="og:image"]&&content'),
            res.host + '/'
          ),
          vod_content: cleanText(pdfh(html, '#detailDescText&&Text') || pdfh(html, '.vod_content&&Text') || pdfh(html, '.content&&Text')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installPianku() {
    var pool = createHostPool([asText(cfg.siteKey), asText(cfg.siteKeyAlt)], cfg.defaultHost);
    function parseCards(html, host) {
      var base = (host || pool.current) + '/';
      var out = [];
      var seen = Object.create(null);
      pdfa(html, '.vod-item, .module-item').forEach(function (it) {
        var href = pdfh(it, 'a[href*="/voddetail/"]&&href') || pdfh(it, 'a&&href');
        if (!href || seen[href]) return;
        var name = cleanText(pdfh(it, '.vod-name&&Text') || pdfh(it, 'a[href*="/voddetail/"]&&title') || pdfh(it, 'img&&alt') || pdfh(it, 'a&&title'));
        if (!name) return;
        seen[href] = true;
        out.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(it, 'img&&data-original') || pdfh(it, 'img&&data-src') || pdfh(it, 'img&&src'), base),
          vod_remarks: cleanText(pdfh(it, '.vod-remarks&&Text'))
        });
      });
      return out;
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: '20', type_name: '电影' }, { type_id: '37', type_name: '剧集' },
          { type_id: '43', type_name: '动漫' }, { type_id: '45', type_name: '综艺' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var res = fetchFromPool(pool, '/');
      return { list: parseCards(res.body, res.host) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, '/vodtype/' + asText(tid) + '-' + page + '.html');
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var res = fetchFromPool(pool, '/vodsearch/-------------.html?wd=' + encodeURIComponent(kw));
      var list = parseCards(res.body, res.host);
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var res = fetchFromPool(pool, asText(vid));
      var html = res.body;
      var activeHost = res.host;
      var hdrs = { 'User-Agent': ua, Referer: activeHost + '/' };
      var shares = extractSharesFromHtml(html);
      var needVerify = false;
      var numM = /(\d+)/.exec(asText(vid));
      if (numM && asText(cfg.fetchApiPath)) {
        var sseRes = requestSoft(activeHost + asText(cfg.fetchApiPath) + numM[1], { headers: hdrs, timeout: 5000 });
        if (sseRes && asText(sseRes.body)) {
          var openHops = 0;
          asText(sseRes.body).split(/\r?\n/).forEach(function (rawLine) {
            var ln = rawLine.trim();
            if (ln.indexOf('data:') !== 0) return;
            var obj = decodeJson(ln.slice(5));
            if (isPlainObject(obj) && asText(obj.type) === 'error' && /(?:人机验证|验证码|turnstile)/i.test(asText(obj.message))) {
              needVerify = true;
              return;
            }
            var item = isPlainObject(obj) && isPlainObject(obj.item) ? obj.item : obj;
            if (!isPlainObject(item) || !asText(item.link)) return;
            var lnk = asText(item.link).trim();
            var pwd = asText(item.password || item.pwd).trim();
            if (asText(cfg.openApiPath) && lnk.indexOf(asText(cfg.openApiPath)) >= 0 && openHops < 8) {
              openHops++;
              var openUrl = resolveEndpoint(lnk, activeHost + '/').url;
              var opRes = requestSoft(openUrl + (openUrl.indexOf('?') >= 0 ? '&' : '?') + 'json=1', { headers: hdrs, timeout: 5000 });
              var opObj = opRes ? decodeJson(opRes.body) : null;
              if (isPlainObject(opObj) && asText(opObj.url)) {
                lnk = asText(opObj.url);
                pwd = asText(opObj.password || pwd);
              }
            }
            if (isSupportedCloud(lnk)) shares.push({ url: lnk, pwd: pwd, label: asText(item.title || item.name) });
          });
        }
      }
      var tabs = buildShareTabs(shares);
      var tabMap = Object.create(null);
      var tabOrder = [];
      var tabRe = /<span[^>]*class=["'][^"']*source-tab-item[^"']*["'][^>]*data-target=["']([^"']+)["'][^>]*>([\s\S]*?)<\/span>/gi;
      var tm;
      while ((tm = tabRe.exec(html)) !== null) {
        var tId = asText(tm[1]).trim();
        var tName = cleanText(tm[2]).replace(/[$#]/g, ' ').trim();
        if (!tId || !tName || /^(?:优酷|奇异|爱奇艺|腾讯|腾讯视频|芒果|芒果TV|B站|哔哩哔哩|bilibili|搜狐|乐视|PPTV)$/i.test(tName)) continue;
        tabMap[tId] = tName;
        tabOrder.push(tId);
      }
      if (tabOrder.length) {
        var paneMap = Object.create(null);
        pdfa(html, 'div.source-pane').forEach(function (paneHtml) {
          var pidM = /\bid=["']([^"']+)["']/i.exec(paneHtml);
          if (!pidM || !tabMap[pidM[1]]) return;
          var eps = [];
          var epRe = /<a[^>]+href=["']([^"']*\/vodplay\/[^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
          var em;
          while ((em = epRe.exec(paneHtml)) !== null) {
            var epLabel = cleanText(em[2]).replace(/[$#]/g, ' ').trim() || ('第' + (eps.length + 1) + '集');
            eps.push(epLabel + '$' + asText(em[1]).trim());
          }
          if (eps.length) paneMap[pidM[1]] = eps.join('#');
        });
        tabOrder.forEach(function (idKey) {
          if (paneMap[idKey]) {
            tabs.froms.push(tabMap[idKey]);
            tabs.urls.push(paneMap[idKey]);
          }
        });
      }
      if (!tabs.froms.length && needVerify) abort('drpy_verification_required');
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeDetailTitle(pdfh(html, 'h1--span--small--em&&Text') || pdfh(html, '.vod-title--span--small--em&&Text') || pdfh(html, 'h1&&Text') || pdfh(html, 'title&&Text')),
          vod_pic: sanitizePoster(
            pdfh(html, '.vod-pic img&&data-original') ||
            pdfh(html, '.vod-pic img&&data-src') ||
            pdfh(html, '.vod-pic img&&src') ||
            pdfh(html, '.module-item-pic img&&data-original') ||
            pdfh(html, '.module-item-pic img&&data-src') ||
            pdfh(html, '.module-item-pic img&&src') ||
            pdfh(html, 'meta[property="og:image"]&&content'),
            activeHost + '/'
          ),
          vod_content: cleanText(pdfh(html, '.vod-desc&&Text')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var s = asText(id).trim();
      if (s.indexOf('mmshare://') === 0 || isSupportedCloud(s)) return playMmShare(flag, id);
      if (/^(?:https?:\/\/[^/?#]+)?\/vodplay\//i.test(s)) {
        var playRes = fetchFromPool(pool, s.replace(/^https?:\/\/[^/?#]+/i, ''));
        var pm = /player_aaaa\s*=\s*(\{[\s\S]*?\})\s*</i.exec(asText(playRes.body));
        var pObj = pm ? decodeJson(pm[1]) : null;
        var pUrl = isPlainObject(pObj) ? asText(pObj.url).trim() : '';
        var enc = isPlainObject(pObj) ? Number(pObj.encrypt || 0) : 0;
        if (pUrl && enc === 1) { try { pUrl = unescape(pUrl); } catch (_) {} }
        else if (pUrl && enc === 2) { try { pUrl = unescape(b64ToUtf8(pUrl)); } catch (_) {} }
        if (/^https?:\/\//i.test(pUrl) && !/^https?:\/\/(?:[^/?#]+\.)?(?:youku|iqiyi|qq|mgtv|bilibili|sohu|le)\.com(?:\/|$)/i.test(pUrl)) {
          return { parse: 0, url: pUrl, header: { 'User-Agent': ua, Referer: playRes.host + '/' } };
        }
      }
      abort('drpy_media_unresolved');
    };
  }

  function installQiwei() {
    var pool = createHostPool(asText(cfg.siteKey || 'qiwei'), cfg.defaultHost);
    function parseCards(html, host) {
      var base = (host || pool.current) + '/';
      return pdfa(html, 'ul.content-list > li, .content-list li').map(function (r) {
        var href = pdfh(r, 'a&&href');
        var name = cleanText(pdfh(r, 'h3&&Text') || pdfh(r, 'img&&alt') || pdfh(r, 'a&&title'));
        if (!href || !name) return null;
        return {
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(r, 'img&&data-original') || pdfh(r, 'img&&data-src') || pdfh(r, 'img&&src'), base),
          vod_remarks: cleanText(pdfh(r, '.bottom&&Text'))
        };
      }).filter(Boolean);
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' }, { type_id: '2', type_name: '剧集' },
          { type_id: '3', type_name: '综艺' }, { type_id: '4', type_name: '动漫' },
          { type_id: '30', type_name: '短剧' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var res = fetchFromPool(pool, '/');
      return { list: parseCards(res.body, res.host) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var res = fetchFromPool(pool, '/vt/' + asText(tid) + '-' + page + '.html');
      var list = parseCards(res.body, res.host);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var list = [];
      var sug = fetchFromPool(pool, '/index.php/ajax/suggest?mid=1&limit=30&wd=' + encodeURIComponent(kw), { timeout: 6500, softFail: true });
      var doc = sug ? decodeJson(sug.body) : null;
      if (isPlainObject(doc) && Array.isArray(doc.list)) {
        list = doc.list.map(function (it) {
          if (!isPlainObject(it) || !it.id || !it.name) return null;
          return { vod_id: '/mv/' + it.id + '.html', vod_name: asText(it.name), vod_pic: sanitizePoster(it.pic, sug.host + '/'), vod_remarks: '' };
        }).filter(Boolean);
      }
      if (!list.length) {
        var vsRes = fetchFromPool(pool, '/vs/-------------.html?wd=' + encodeURIComponent(kw), { timeout: 8000, softFail: true });
        if (vsRes) list = parseCards(vsRes.body, vsRes.host);
      }
      if (!list.length) {
        var fb = fetchFromPool(pool, '/vs/' + encodeURIComponent(kw) + '----------1---.html');
        list = parseCards(fb.body, fb.host);
      }
      return { page: 1, pagecount: 1, limit: 30, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var res = fetchFromPool(pool, asText(vid));
      var html = res.body;
      var tabs = buildShareTabs(extractSharesFromHtml(html));
      var froms = tabs.froms.slice();
      var urls = tabs.urls.slice();
      var pyTabs = pdfa(html, '#url .py-tabs li');
      var pyLists = pdfa(html, '#url .bd ul.player');
      for (var i = 0; i < pyLists.length; i++) {
        var eps = [];
        pdfa(pyLists[i], 'a[href]').forEach(function (a, idx) {
          var href = pdfh(a, 'a&&href');
          var epN = cleanText(a) || ('第' + (idx + 1) + '集');
          if (href) eps.push(epN.replace(/[$#]/g, ' ') + '$qwplay:' + href);
        });
        if (eps.length) {
          froms.push(cleanText(pyTabs[i] || ('在线' + (i + 1))));
          urls.push(eps.join('#'));
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeDetailTitle(pdfh(html, '.main-ui-meta h1--span--small--em&&Text') || pdfh(html, '.main-ui-meta h1&&Text') || pdfh(html, 'h1--span--small--em&&Text') || pdfh(html, 'h1&&Text')),
          vod_pic: sanitizePoster(pdfh(html, '.imgblock img&&data-original') || pdfh(html, '.imgblock img&&data-src') || pdfh(html, '.imgblock img&&src') || pdfh(html, 'meta[property="og:image"]&&content'), res.host + '/'),
          vod_content: cleanText(pdfh(html, '.zkjj_a&&Text') || pdfh(html, '.sqjj_a&&Text')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var s = asText(id).trim();
      if (s.indexOf('qwplay:') === 0) {
        var res = fetchFromPool(pool, s.slice(7));
        var m = /player_aaaa\s*=\s*(\{[\s\S]*?\})\s*</i.exec(res.body);
        var pj = m ? decodeJson(m[1]) : null;
        if (isPlainObject(pj) && asText(pj.url)) {
          var u = asText(pj.url);
          if (Number(pj.encrypt) === 1) u = unescape(u);
          else if (Number(pj.encrypt) === 2) u = unescape(b64ToUtf8(u));
          if (/^https?:\/\//i.test(u)) return { parse: 0, url: resolveEndpoint(u).url, header: { 'User-Agent': ua, Referer: res.host + '/' } };
        }
      }
      return playMmShare(flag, id);
    };
  }

  function installYidong() {
    var hdrs = {
      'User-Agent': ua,
      'Content-Type': 'application/json;charset=UTF-8',
      Origin: asText(cfg.originUrl),
      Referer: asText(cfg.refererUrl)
    };
    function apiPost(endpoint, payload) {
      var res = requestHttp(asText(cfg.apiBase) + endpoint, { method: 'POST', headers: hdrs, body: JSON.stringify(payload) });
      var doc = decodeJson(res.body);
      if (!isPlainObject(doc)) abort('drpy_source_response');
      return isPlainObject(doc.data) ? doc.data : doc;
    }
    function mapCard(it) {
      if (!isPlainObject(it) || !it.id || !it.title) return null;
      return {
        vod_id: asText(it.id),
        vod_name: asText(it.title),
        vod_pic: sanitizePoster(it.appCoverUrl || it.pcCoverUrl, asText(cfg.originUrl) + '/'),
        vod_remarks: asText(it.score || it.updateTime || '')
      };
    }
    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '动漫' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var d = apiPost('qryPageColumnVideo', { columnId: 1, cateIdList: [], pageIndex: 1, pageSize: 12, searchKey: '' });
      return { list: (Array.isArray(d.list) ? d.list : []).map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var d = apiPost('qryPageColumnVideo', { columnId: Number(tid) || 1, cateIdList: [], pageIndex: page, pageSize: 12, searchKey: '' });
      var list = (Array.isArray(d.list) ? d.list : []).map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 9 ? page + 1 : page, limit: 12, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 12, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var d = apiPost('qryPageColumnVideo', { columnId: 0, cateIdList: [], pageIndex: page, pageSize: 12, searchKey: kw });
      var list = (Array.isArray(d.list) ? d.list : []).map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 9 ? page + 1 : page, limit: 12, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = apiPost('qryVideoDetail', { videoId: asText(vid), fprint: randomHex(32) });
      var shares = isSupportedCloud(d.resUrl) ? [{ url: asText(d.resUrl), pwd: asText(d.resPwd || ''), label: asText(d.title) }] : [];
      var tabs = buildShareTabs(shares);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.title),
          vod_pic: sanitizePoster(d.appCoverUrl || d.pcCoverUrl, asText(cfg.originUrl) + '/'),
          vod_content: cleanText(d.videoDesc || d.intro),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installAipanso() {
    var base = asText(cfg.defaultHost).replace(/\/+$/, '');
    var hdrs = { 'User-Agent': ua, Referer: base + '/' };
    __drpy.home = function () { return { class: [], filters: {} }; };
    __drpy.homeVod = function () { return { list: [] }; };
    __drpy.category = function () { return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] }; };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var html = requestHttp(asText(cfg.searchUrlPrefix) + encodeURIComponent(kw) + '&p=all&page=' + page, { headers: hdrs }).body;
      var list = pdfa(html, 'van-row').map(function (r) {
        var href = pdfh(r, 'a[href^="/s/"]&&href');
        var title = cleanText(pdfh(r, '[name="content-title"]&&Text') || pdfh(r, 'a&&Text'));
        if (!href || !title) return null;
        return { vod_id: packPanId({ href: href, title: title }), vod_name: title, vod_pic: '', vod_remarks: '网盘搜索' };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var info = unpackPanId(vid);
      var cvTarget = asText(cfg.cvUrlPrefix) + asText(info.href).split('/').pop();
      var shares = [];
      var r = requestSoft(cvTarget, { headers: hdrs, redirect: 0, timeout: 8000 });
      var loc = r && r.headers ? asText(r.headers.location || r.headers.Location) : '';
      if (isSupportedCloud(loc)) {
        shares.push({ url: loc, pwd: '', label: info.title });
      } else {
        var r2 = requestSoft(cvTarget, { headers: hdrs, timeout: 8000 });
        if (r2 && asText(r2.body)) shares = extractSharesFromHtml(r2.body);
      }
      var tabs = buildShareTabs(shares);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.title || '网盘资源'),
          vod_pic: '',
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installMergedPanSearch() {
    __drpy.home = function () { return { class: [], filters: {} }; };
    __drpy.homeVod = function () { return { list: [] }; };
    __drpy.category = function () { return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] }; };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 30, total: 0, list: [] };
      var merged = null;
      if (cfg.adapter === 'wexhaiyin-v1') {
        var hosts = collectSiteHosts('', [cfg.defaultHost, cfg.site0, cfg.site1, cfg.site2, cfg.site3, cfg.site4]);
        for (var i = 0; i < hosts.length; i++) {
          var r = requestSoft(hosts[i] + asText(cfg.searchApiPath) + encodeURIComponent(kw), { headers: { 'User-Agent': ua }, timeout: 6000 });
          var j = r ? decodeJson(r.body) : null;
          if (isPlainObject(j) && isPlainObject(j.data) && isPlainObject(j.data.merged_by_type)) {
            merged = j.data.merged_by_type;
            break;
          }
        }
      } else {
        var qpHdrs = { 'User-Agent': ua, Referer: asText(cfg.refererUrl), Origin: asText(cfg.defaultHost).replace(/\/+$/, ''), 'Content-Type': 'application/json' };
        var tr = requestSoft(asText(cfg.tokenUrl), { headers: qpHdrs, timeout: 5000 });
        var tj = tr ? decodeJson(tr.body) : null;
        var tok = isPlainObject(tj) ? asText(tj.token || (isPlainObject(tj.data) && tj.data.token)) : '';
        if (tok) qpHdrs['X-QP-K'] = tok;
        var sr = requestSoft(asText(cfg.searchApiUrl), { method: 'POST', headers: qpHdrs, body: JSON.stringify({ kw: kw, res: 'merge', src: 'all' }), timeout: 8000 });
        var sj = sr ? decodeJson(sr.body) : null;
        if (isPlainObject(sj) && isPlainObject(sj.data) && isPlainObject(sj.data.merged_by_type)) {
          merged = sj.data.merged_by_type;
        }
      }

      var list = [];
      if (isPlainObject(merged)) {
        var kwLower = kw.toLowerCase();
        var order = ['quark', 'baidu', 'uc', 'aliyun'];
        Object.keys(merged).forEach(function (k) { if (order.indexOf(k) < 0) order.push(k); });
        var seenUrl = Object.create(null);
        var anyKwMatch = false;
        var rawByBucket = Object.create(null);
        order.forEach(function (bKey) {
          var arr = Array.isArray(merged[bKey]) ? merged[bKey].slice() : [];
          arr.sort(function (a, b) {
            return asText(b && (b.datetime || b.time || '')).localeCompare(asText(a && (a.datetime || a.time || '')));
          });
          var cleaned = [];
          arr.forEach(function (it) {
            var u = asText(it && (it.url || it.link)).trim();
            if (!isSupportedCloud(u)) return;
            var uBase = u.split('?')[0];
            if (seenUrl[uBase]) return;
            seenUrl[uBase] = 1;
            var title = cleanText(it.note || it.title || kw) || kw;
            var matchesKw = title.toLowerCase().indexOf(kwLower) >= 0;
            if (matchesKw) anyKwMatch = true;
            var combined = title + ' ' + asText(it.files || '');
            cleaned.push({
              title: title,
              url: u,
              pwd: asText(it.password || it.pwd || ''),
              prov: cloudProviderLabel(u),
              matchesKw: matchesKw,
              archiveOnly: ARCHIVE_EXT_RE.test(combined) && !MEDIA_EXT_RE.test(combined)
            });
          });
          rawByBucket[bKey] = cleaned;
        });

        var ranked = Object.create(null);
        order.forEach(function (k) {
          var arr = (rawByBucket[k] || []).filter(function (x) { return !anyKwMatch || x.matchesKw; });
          arr.sort(function (a, b) { return a.archiveOnly === b.archiveOnly ? 0 : (a.archiveOnly ? 1 : -1); });
          ranked[k] = arr;
        });

        var interleaved = [];
        var cursor = Object.create(null);
        var advanced = true;
        while (interleaved.length < 60 && advanced) {
          advanced = false;
          for (var p = 0; p < order.length && interleaved.length < 60; p++) {
            var pk = order[p];
            var pos = cursor[pk] || 0;
            var bArr = ranked[pk] || [];
            if (pos < bArr.length) {
              interleaved.push(bArr[pos]);
              cursor[pk] = pos + 1;
              advanced = true;
            }
          }
        }

        for (var idx = 0; idx < interleaved.length; idx++) {
          var primary = interleaved[idx];
          var backups = [];
          for (var bi = 0; bi < interleaved.length && backups.length < 3; bi++) {
            if (bi !== idx && interleaved[bi].url !== primary.url) {
              backups.push({ url: interleaved[bi].url, pwd: interleaved[bi].pwd, label: interleaved[bi].title });
            }
          }
          list.push({
            vod_id: packPanId({ title: primary.title, url: primary.url, pwd: primary.pwd, backups: backups }),
            vod_name: primary.title,
            vod_pic: '',
            vod_remarks: primary.prov
          });
        }
      }
      return { page: 1, pagecount: 1, limit: 60, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var info = unpackPanId(vid);
      var allShares = [{ url: info.url, pwd: info.pwd, label: info.title }];
      if (Array.isArray(info.backups)) {
        info.backups.forEach(function (b) { if (isPlainObject(b)) allShares.push(b); });
      }
      var tabs = buildShareTabs(allShares);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.title || '网盘资源'),
          vod_pic: '',
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  function installKaka() {
    var base = asText(cfg.defaultHost).replace(/\/+$/, '');
    __drpy.home = function () { return { class: [], filters: {} }; };
    __drpy.homeVod = function () { return { list: [] }; };
    __drpy.category = function () { return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] }; };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 30, total: 0, list: [] };
      var res = requestHttp(asText(cfg.searchApiPrefix) + encodeURIComponent(kw) + asText(cfg.searchApiSuffix), {
        headers: { 'User-Agent': ua, Referer: base + '/search?q=' + encodeURIComponent(kw) }
      });
      var doc = decodeJson(res.body);
      var rows = isPlainObject(doc) && isPlainObject(doc.data) && Array.isArray(doc.data.results)
        ? doc.data.results
        : (isPlainObject(doc) && Array.isArray(doc.results) ? doc.results : []);
      var list = rows.map(function (row) {
        if (!isPlainObject(row)) return null;
        var title = cleanText(row.title || row.name || kw);
        var links = Array.isArray(row.links) ? row.links : (asText(row.first_url || row.url) ? [{ url: row.first_url || row.url }] : []);
        if (!links.length) return null;
        return { vod_id: packPanId({ title: title, links: links }), vod_name: title, vod_pic: '', vod_remarks: asText(row.cloud_type || '网盘') };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 30, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var info = unpackPanId(vid);
      var links = Array.isArray(info.links) ? info.links : [];
      var shares = [];
      links.forEach(function (entry) {
        var lk = isPlainObject(entry) ? asText(entry.url || entry.link) : asText(entry);
        var pwd = isPlainObject(entry) ? asText(entry.pwd || entry.password) : '';
        if (!lk) return;
        if (!isSupportedCloud(lk) && (lk.indexOf('/api/wash') >= 0 || (asText(cfg.washApiUrl) && lk.indexOf(asText(cfg.washApiUrl)) === 0))) {
          var wr = requestSoft(resolveEndpoint(lk, base + '/').url, { headers: { 'User-Agent': ua, Referer: base + '/search' }, timeout: 6000 });
          var wj = wr ? decodeJson(wr.body) : null;
          if (isPlainObject(wj)) lk = asText(wj.raw_url || (isPlainObject(wj.data) && wj.data.raw_url) || lk);
        }
        if (isSupportedCloud(lk)) shares.push({ url: lk, pwd: pwd, label: info.title });
      });
      var tabs = buildShareTabs(shares);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.title || '网盘资源'),
          vod_pic: '',
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShare;
  }

  var macAdapters = [
    'wexduoduo-v1', 'wexhuban-v1', 'wexkuaiying-v1', 'wexlabi-v1',
    'wexmuou-v1', 'wexshandian-v1', 'wexxiaopan-v1', 'wexzhizhen-v1',
    'wexwogg-v1', 'wexhuajuan-v1'
  ];
  if (macAdapters.indexOf(cfg.adapter) >= 0) {
    installMacCmsPan();
    return;
  }
  var registry = {
    'wexjutou-v1': installJutou,
    'wexzhinan-v1': installZhinan,
    'wexwoniu-v1': installWoniu,
    'wexpianku-v1': installPianku,
    'wexqiwei-v1': installQiwei,
    'wexyidong-v1': installYidong,
    'wexaipanso-v1': installAipanso,
    'wexhaiyin-v1': installMergedPanSearch,
    'wexquanpan-v1': installMergedPanSearch,
    'wexkaka-v1': installKaka
  };
  var installer = registry[cfg.adapter];
  if (!installer) abort('drpy_source_unavailable');
  installer();
}

module.exports = function wexPanRule(config) {
  if (!config || !SUPPORTED_WEX_PAN.includes(config.adapter) || !/^https?:\/\//.test(config.origin)) {
    throw Error('endpoint configuration required');
  }
  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule={title:' + JSON.stringify(config.adapter) + ',host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:12000,预处理:"js:rule._install();",_install:' + installWexPanRuntime.toString() + '};';
};
