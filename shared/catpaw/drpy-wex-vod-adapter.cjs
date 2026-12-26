// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { VOD_WEX_ADAPTERS } = require('./drpy-wex-extractor.cjs');

function installKinoWexVod() {
  // ---- Core runtime & sanitization helpers ----
  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }
  function isMap(v) {
    return Boolean(v) && typeof v === 'object' && !Array.isArray(v);
  }
  function asText(v) {
    return v === undefined || v === null || v === 'null' ? '' : String(v);
  }
  function stripMarkup(v) {
    return asText(v)
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"')
      .replace(/&amp;/g, '&')
      .replace(/&nbsp;/g, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }
  function normalizeTitle(v) {
    return stripMarkup(v)
      .replace(/\s*(?:更新至|更至|连载至|全集|共\d+集|第\d+(?:-\d+)?集|全\d+集|已完结|完结)[^\s|/_-]*$/g, '')
      .trim();
  }
  function looksLikeVodPayload(body) {
    return /(?:\/voddetail\/|\/vodplay\/|\/vod\/detail\/|module-item|vod-item|vodlist|myui-vodlist|stui-vodlist|video-info|"vod_id"\s*:|"vodId"\s*:|"source_list_source"\s*:|"code"\s*:\s*1\b[\s\S]{0,160}"list"\s*:\s*\[)/i.test(body);
  }
  function hasChallengePage(body, statusCode) {
    var text = asText(body);
    if (!text) return false;
    if (/(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|<title>\s*Just a moment\.\.\.\s*<\/title>|Attention Required!\s*\|\s*Cloudflare|Checking your browser|正在验证您的浏览器|系统安全验证|verify you are human|请完成滑块验证|verifySlider|验证码不正确)/i.test(text)) {
      return true;
    }
    var code = Number(statusCode) || 0;
    var blocked = code === 401 || code === 403 || code === 429 || code === 503;
    if (!blocked && (text.length >= 24000 || looksLikeVodPayload(text))) return false;
    return /(?:challenges\.cloudflare\.com|cf-turnstile|人机验证)/i.test(text) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(text);
  }
  function guardChallenge(body, statusCode) {
    if (hasChallengePage(body, statusCode)) abort('drpy_verification_required');
  }
  function resolveEndpoint(raw, base) {
    var val = asText(raw).trim();
    if (!val || val.length > 8192 || /[\x00-\x20\x7f\\]/.test(val)) abort('drpy_media_protocol');
    if (val.indexOf('//') === 0) val = 'https:' + val;
    var resolved;
    try {
      resolved = joinUrl(base || (cfg.origin + '/'), val);
    } catch (_) {
      abort('drpy_media_protocol');
    }
    var match = /^(https?):\/\/([^/?#@]+)([^#]*)$/i.exec(resolved);
    if (!match) abort('drpy_media_protocol');
    return {
      url: resolved,
      origin: match[1].toLowerCase() + '://' + match[2].toLowerCase(),
      path: match[3] || '/'
    };
  }
  function sanitizePoster(raw, base) {
    var pic = asText(raw).trim();
    if (!pic || /^data:/i.test(pic) || /(?:sogoucdn\.com|imagehub\.cc|\/loading\.|\/lazyload\.|\/nopic|\/none\.|\/blank\.|\/default_pic)/i.test(pic)) {
      return '';
    }
    if (pic.indexOf('//') === 0) pic = 'https:' + pic;
    try {
      var u = joinUrl(base || (cfg.origin + '/'), pic);
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(u) && !/[\x00-\x20\x7f\\]/.test(u) ? u : '';
    } catch (_) {
      return '';
    }
  }
  function sanitizeHeaders(input) {
    var out = {};
    if (!isMap(input)) return out;
    var keys = Object.keys(input);
    for (var i = 0; i < keys.length; i++) {
      var raw = input[keys[i]];
      if (raw === undefined || raw === null) continue;
      var k = asText(keys[i]).trim();
      var v = String(raw).replace(/[\r\n\0]/g, '').trim();
      if (k) out[k] = v;
    }
    return out;
  }
  function isStreamUrl(u) {
    return /^https?:\/\/[^?#]+\.(?:m3u8|mp4|flv|mpd|mkv|ts|mp3|m4a)(?:[?#]|$)/i.test(asText(u).trim());
  }
  function parseJsonLenient(raw) {
    var text = asText(raw).replace(/^\uFEFF/, '').trim();
    if (!text) return null;
    try {
      return JSON.parse(text);
    } catch (_) {
      var tail = Math.max(text.lastIndexOf('}'), text.lastIndexOf(']'));
      if (tail > 0) {
        try { return JSON.parse(text.slice(0, tail + 1)); } catch (_2) {}
      }
      return null;
    }
  }
  function emptySearch(limit) {
    return { page: 1, pagecount: 1, limit: limit || 20, total: 0, list: [] };
  }
  function cleanEpTitle(name) {
    return asText(name).replace(/[$#]/g, ' ').trim();
  }
  function cleanFromName(name) {
    return asText(name).replace(/\$\$\$/g, ' ').trim();
  }

  // ---- Encoding, digest, cipher & randomness helpers ----
  function encodeB64(text) {
    return CryptoJS.enc.Base64.stringify(CryptoJS.enc.Utf8.parse(asText(text)));
  }
  function decodeB64(b64) {
    var norm = asText(b64).trim().replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    return CryptoJS.enc.Base64.parse(norm).toString(CryptoJS.enc.Utf8);
  }
  function md5Digest(s) { return CryptoJS.MD5(asText(s)).toString(); }
  function sha1Digest(s) { return CryptoJS.SHA1(asText(s)).toString(); }
  function sha256Digest(s) { return CryptoJS.SHA256(asText(s)).toString(); }

  function aesCbcDec(cipherB64, keyStr, ivStr) {
    var norm = asText(cipherB64).trim().replace(/\\/g, '').replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    var mode = keyStr.length > 16 ? 'aes-256-cbc' : 'aes-128-cbc';
    var res = nodeCipher('decrypt', mode, encodeB64(keyStr), encodeB64(ivStr), norm, '');
    return decodeB64(res.data);
  }
  function aesCbcEnc(plain, keyStr, ivStr) {
    var mode = keyStr.length > 16 ? 'aes-256-cbc' : 'aes-128-cbc';
    return nodeCipher('encrypt', mode, encodeB64(keyStr), encodeB64(ivStr), encodeB64(plain), '').data;
  }
  function aesEcbDec(cipherB64, keyStr) {
    var norm = asText(cipherB64).trim().replace(/\\/g, '').replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    var mode = keyStr.length > 16 ? 'aes-256-ecb' : 'aes-128-ecb';
    var res = nodeCipher('decrypt', mode, encodeB64(keyStr), '', norm, '');
    return decodeB64(res.data);
  }
  function aesEcbEnc(plain, keyStr) {
    var mode = keyStr.length > 16 ? 'aes-256-ecb' : 'aes-128-ecb';
    return nodeCipher('encrypt', mode, encodeB64(keyStr), '', encodeB64(plain), '').data;
  }
  function randHex(len) {
    var bytes = new Uint8Array(Math.ceil(len / 2));
    crypto.getRandomValues(bytes);
    var hex = '';
    for (var i = 0; i < bytes.length; i++) hex += ('0' + bytes[i].toString(16)).slice(-2);
    return hex.slice(0, len);
  }
  function randUuid() {
    var h = randHex(32);
    return h.slice(0, 8) + '-' + h.slice(8, 12) + '-4' + h.slice(13, 16) + '-a' + h.slice(17, 20) + '-' + h.slice(20, 32);
  }
  function randFromCharset(len, charset) {
    var bytes = new Uint8Array(len);
    crypto.getRandomValues(bytes);
    var out = '';
    for (var i = 0; i < len; i++) out += charset.charAt(bytes[i] % charset.length);
    return out;
  }

  // ---- HTTP & remote bootstrap helpers ----
  var softChallengeFlag = false;
  function fetchStrict(url, opts) {
    var target = resolveEndpoint(url).url;
    var reqOpts = Object.assign({ timeout: 10000 }, opts || {});
    if (reqOpts.headers) reqOpts.headers = sanitizeHeaders(reqOpts.headers);
    var resp;
    try {
      resp = req(target, reqOpts);
    } catch (err) {
      abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable');
    }
    if (!resp || typeof resp.content !== 'string') abort('drpy_source_unavailable');
    guardChallenge(resp.content, resp.code);
    return resp;
  }
  function fetchSoft(url, opts) {
    softChallengeFlag = false;
    try {
      var target = resolveEndpoint(url).url;
      var reqOpts = Object.assign({ timeout: 6000 }, opts || {});
      if (reqOpts.headers) reqOpts.headers = sanitizeHeaders(reqOpts.headers);
      var resp = req(target, reqOpts);
      if (!resp || typeof resp.content !== 'string') return null;
      if (hasChallengePage(resp.content, resp.code)) {
        softChallengeFlag = true;
        return null;
      }
      return resp;
    } catch (_) {
      return null;
    }
  }
  function decryptBootstrapText(raw) {
    var s = asText(raw).replace(/^\uFEFF/, '').trim();
    if (!s) return '';
    if (/^[\{\[]|^https?:\/\//i.test(s)) return s;
    try {
      return aesCbcDec(s, asText(cfg.remoteAesKey), asText(cfg.remoteAesIv)).replace(/^\uFEFF/, '').trim();
    } catch (_) {
      return '';
    }
  }
  var bootstrapCache = null;
  var bootstrapLastAttempt = 0;
  function loadWexBootstrap(needSiteUrl) {
    var hasMemSite = bootstrapCache && asText(bootstrapCache.siteUrl);
    var hasMemMap = bootstrapCache && isMap(bootstrapCache.siteConfig) && Object.keys(bootstrapCache.siteConfig).length > 0;
    if (bootstrapCache && (needSiteUrl ? hasMemSite : (hasMemMap || hasMemSite))) {
      return bootstrapCache;
    }
    var stored = local.get('wex-remote', 'cfg_v1');
    var storedFresh = isMap(stored) && Number(stored.exp) > Date.now();
    var hasStoredSite = storedFresh && asText(stored.siteUrl);
    var hasStoredMap = storedFresh && isMap(stored.siteConfig) && Object.keys(stored.siteConfig).length > 0;
    if (storedFresh && (needSiteUrl ? hasStoredSite : hasStoredMap)) {
      bootstrapCache = stored;
      return stored;
    }
    if (bootstrapLastAttempt && Date.now() - bootstrapLastAttempt < 8000) {
      return storedFresh ? stored : { siteUrl: '', mySiteUrl: '', siteConfig: {}, exp: 0 };
    }
    bootstrapLastAttempt = Date.now();
    var t0 = Date.now();
    var hdrs = { 'User-Agent': asText(cfg.remoteUa || cfg.userAgent || 'Mozilla/5.0'), Accept: 'application/json,text/plain,*/*' };
    var siteUrl = hasStoredSite ? asText(stored.siteUrl) : (hasMemSite ? asText(bootstrapCache.siteUrl) : '');
    if (needSiteUrl && !siteUrl) {
      var apiList = [cfg.apiTxt0, cfg.apiTxt1, cfg.apiTxt2, cfg.apiTxt3].map(asText).filter(Boolean);
      for (var i = 0; i < apiList.length; i++) {
        if (Date.now() - t0 > 7500) break;
        var ar = fetchSoft(apiList[i], { headers: hdrs, timeout: 3500 });
        if (ar && ar.code >= 200 && ar.code < 300) {
          var line = decryptBootstrapText(ar.content).split(/[\r\n]+/)[0].trim().replace(/\/+$/, '');
          if (/^https?:\/\//i.test(line)) { siteUrl = line; break; }
        }
      }
    }
    var siteConfig = hasStoredMap ? stored.siteConfig : (hasMemMap ? bootstrapCache.siteConfig : {});
    if (!Object.keys(siteConfig).length && (!needSiteUrl || Date.now() - t0 <= 4500)) {
      var itemList = [cfg.itemTxt0, cfg.itemTxt1, cfg.itemTxt2].map(asText).filter(Boolean);
      for (var j = 0; j < itemList.length; j++) {
        if (Date.now() - t0 > 8500) break;
        var ir = fetchSoft(itemList[j], { headers: hdrs, timeout: 3500 });
        if (ir && ir.code >= 200 && ir.code < 300) {
          var meta = parseJsonLenient(decryptBootstrapText(ir.content));
          if (isMap(meta)) {
            var cfgSiteUrl = asText(meta.config_site).trim();
            if (/^https?:\/\//i.test(cfgSiteUrl) && Date.now() - t0 <= 8500) {
              var sr = fetchSoft(cfgSiteUrl, { headers: hdrs, timeout: 4000 });
              if (sr && sr.code >= 200 && sr.code < 300) {
                var parsedMap = parseJsonLenient(decryptBootstrapText(sr.content));
                if (isMap(parsedMap)) siteConfig = parsedMap;
              }
            }
            break;
          }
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
      bootstrapCache = result;
      local.set('wex-remote', 'cfg_v1', result);
    }
    return result;
  }
  function collectCandidateHosts(siteKeys, defaults) {
    var hosts = [];
    function addHost(raw) {
      var h = asText(raw).trim().replace(/\/+$/, '');
      if (/^https?:\/\/[^/?#@]+$/i.test(h) && hosts.indexOf(h) < 0) hosts.push(h);
    }
    if (isMap(cfg.ext)) {
      addHost(cfg.ext.site);
      addHost(cfg.ext.siteUrl);
      addHost(cfg.ext.host);
      addHost(cfg.ext.url);
    }
    if (/^https?:\/\//i.test(asText(cfg.extText))) {
      var tokens = asText(cfg.extText).split(/[|,;\s]+/);
      for (var t = 0; t < tokens.length; t++) addHost(tokens[t]);
    }
    var keys = Array.isArray(siteKeys) ? siteKeys : (siteKeys ? [siteKeys] : []);
    if (keys.length && cfg.apiTxt0) {
      var boot = loadWexBootstrap(false);
      var sc = boot && isMap(boot.siteConfig) ? boot.siteConfig : null;
      if (sc) {
        for (var ki = 0; ki < keys.length; ki++) {
          var val = sc[keys[ki]];
          if (Array.isArray(val)) {
            for (var vi = 0; vi < val.length; vi++) addHost(val[vi]);
          } else if (typeof val === 'string') {
            var segs = val.split(/[|,;\s]+/);
            for (var si = 0; si < segs.length; si++) addHost(segs[si]);
          }
        }
      }
    }
    if (Array.isArray(defaults)) {
      for (var d = 0; d < defaults.length; d++) addHost(defaults[d]);
    }
    if (!hosts.length) addHost(cfg.origin);
    return hosts;
  }
  function packEp(obj) {
    return 'ep1:' + encodeB64(JSON.stringify(obj));
  }
  function unpackEp(raw) {
    var s = asText(raw).trim();
    if (s.indexOf('ep1:') === 0) {
      var obj = parseJsonLenient(decodeB64(s.slice(4)));
      if (isMap(obj)) return obj;
    }
    return null;
  }

  var ADAPTERS = {};

  // ---- Adapter 1: wexappv7-v1 ----
  ADAPTERS['wexappv7-v1'] = function () {
    var cached = null;
    function getState() {
      if (cached) return cached;
      var ext = isMap(cfg.ext) ? cfg.ext : {};
      var inner = isMap(ext.ext) ? ext.ext : {};
      var keyName = asText(ext.config || inner.config).trim();
      if (!keyName && asText(cfg.extText) && asText(cfg.extText).indexOf('{') !== 0 && !/^https?:\/\//i.test(asText(cfg.extText))) {
        keyName = asText(cfg.extText).trim();
      }
      if (!keyName) keyName = 'AppV7Dsx';
      var cryptoEndpoint = asText(ext.crypto || inner.crypto).trim();
      if (!/^https?:\/\//i.test(cryptoEndpoint)) {
        var boot = loadWexBootstrap(true);
        if (!boot.mySiteUrl) abort('drpy_source_unavailable');
        cryptoEndpoint = boot.mySiteUrl.replace(/\/+$/, '') + '/appv7/crypto.php';
      }
      var sep = cryptoEndpoint.indexOf('?') >= 0 ? '&' : '?';
      var r = fetchStrict(cryptoEndpoint + sep + 'action=config&key=' + encodeURIComponent(keyName), {
        headers: { 'User-Agent': asText(cfg.remoteUa || 'okhttp/4.12.0'), Accept: 'application/json,*/*' }
      });
      var doc = parseJsonLenient(r.content);
      var data = isMap(doc) && isMap(doc.data) ? doc.data : doc;
      if (!isMap(data) || !asText(data.host) || !asText(data.key)) abort('drpy_source_response');
      cached = { cryptoEndpoint: cryptoEndpoint, spec: data };
      return cached;
    }
    function invokeCrypto(action, payload) {
      var st = getState();
      var sep = st.cryptoEndpoint.indexOf('?') >= 0 ? '&' : '?';
      var r = fetchStrict(st.cryptoEndpoint + sep + 'action=' + encodeURIComponent(action), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'User-Agent': asText(cfg.remoteUa || 'okhttp/4.12.0') },
        body: JSON.stringify(payload)
      });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return isMap(doc.data) ? doc.data : doc;
    }
    function rpcCall(method, params) {
      var st = getState();
      var spec = st.spec;
      var plain = JSON.stringify({ method: method, data: params || {}, csrf: Date.now() });
      var enc = invokeCrypto('encrypt', { key: asText(spec.key), raw: plain });
      var cipher = asText(enc.body || enc.raw || enc.result || enc.data);
      if (!cipher) abort('drpy_source_response');
      var r = fetchStrict(asText(spec.host).replace(/\/+$/, '') + '/v7/logs', {
        method: 'POST',
        headers: {
          'Content-Type': 'text/plain; charset=utf-8',
          'User-Agent': asText(spec.user_agent || 'okhttp/4.12.0'),
          version: asText(spec.version),
          'version-number': asText(spec.version_number),
          'pk-id': asText(spec.pk_id),
          'build-time': asText(spec.build_time),
          platform: asText(spec.platform || 'android'),
          'platform-version': asText(spec.platform_version || '12')
        },
        body: cipher
      });
      var bodyText = asText(r.content).trim();
      var parsed = bodyText.indexOf('{') === 0 ? parseJsonLenient(bodyText) : null;
      if (!isMap(parsed)) {
        var dec = invokeCrypto('decrypt', { key: asText(spec.key), raw: bodyText });
        var raw = dec.raw || dec.body || dec.result || dec;
        parsed = typeof raw === 'string' ? parseJsonLenient(raw) : (isMap(raw) ? raw : null);
      }
      if (!isMap(parsed)) abort('drpy_source_response');
      return parsed;
    }
    function toCard(row, host) {
      if (!isMap(row)) return null;
      var id = asText(row.vod_id || row.id).trim();
      var name = asText(row.vod_name || row.name || row.title).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(row.vod_pic || row.pic || row.cover, host + '/'),
        vod_remarks: asText(row.vod_remarks || row.vod_version || row.remarks).trim()
      };
    }
    function extractRows(res) {
      return Array.isArray(res.data) ? res.data : (isMap(res.data) && Array.isArray(res.data.list) ? res.data.list : []);
    }

    __drpy.home = function () {
      getState();
      var rows = extractRows(rpcCall('nav', {}));
      var classes = [];
      var filters = {};
      var filterSpecs = [['class', '剧情'], ['area', '地区'], ['lang', '语言'], ['year', '年份']];
      for (var i = 0; i < rows.length; i++) {
        var row = rows[i];
        if (!isMap(row)) continue;
        var tid = asText(row.type_id).trim();
        var tname = asText(row.type_name).trim();
        if (!tid || !tname) continue;
        classes.push({ type_id: tid, type_name: tname });
        var te = isMap(row.type_extend) ? row.type_extend : {};
        var defs = [];
        for (var f = 0; f < filterSpecs.length; f++) {
          var fk = filterSpecs[f][0], fn = filterSpecs[f][1];
          var vals = asText(te[fk]).split(',').map(function (x) { return x.trim(); }).filter(Boolean);
          if (vals.length) {
            defs.push({
              key: fk,
              name: fn,
              value: [{ n: '全部', v: '' }].concat(vals.map(function (x) { return { n: x, v: x }; }))
            });
          }
        }
        defs.push({
          key: 'order',
          name: '排序',
          value: [{ n: '最新', v: '最新' }, { n: '最热', v: '最热' }, { n: '评分', v: '评分' }]
        });
        filters[tid] = defs;
      }
      return { class: classes, filters: filters };
    };
    __drpy.homeVod = function () {
      var host = asText(getState().spec.host).replace(/\/+$/, '');
      var nav = rpcCall('nav', {});
      var arr = Array.isArray(nav.data) ? nav.data : [];
      var firstTid = arr.length && isMap(arr[0]) ? asText(arr[0].type_id) : '1';
      var res = rpcCall('video_list', { pg: 1, tid: Number(firstTid) || firstTid, class: '', area: '', lang: '', year: '', order: '最新' });
      return { list: extractRows(res).map(function (x) { return toCard(x, host); }).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var host = asText(getState().spec.host).replace(/\/+$/, '');
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var res = rpcCall('video_list', {
        pg: page,
        tid: /^\d+$/.test(asText(tid)) ? Number(tid) : asText(tid),
        class: asText(ext.class),
        area: asText(ext.area),
        lang: asText(ext.lang),
        year: asText(ext.year),
        order: asText(ext.order || '最新')
      });
      var list = extractRows(res).map(function (x) { return toCard(x, host); }).filter(Boolean);
      return {
        page: page,
        pagecount: Number(res.pagecount) || (list.length >= 12 ? page + 1 : page),
        limit: 20,
        total: Number(res.total) || 999,
        list: list
      };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var host = asText(getState().spec.host).replace(/\/+$/, '');
      var page = Math.max(1, Number(pg) || 1);
      var res = rpcCall('search', { pg: page, text: kw });
      var list = extractRows(res).map(function (x) { return toCard(x, host); }).filter(Boolean);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var spec = getState().spec;
      var host = asText(spec.host).replace(/\/+$/, '');
      var res = rpcCall('video_detail', {
        id: /^\d+$/.test(asText(vid)) ? Number(vid) : asText(vid),
        sign_md5: asText(spec.sign_md5),
        apk_path: asText(cfg.apkPrefix) + asText(spec.pk_id) + asText(cfg.apkSuffix),
        apk_length: Number(spec.apk_length) || 0
      });
      var body = isMap(res.data) ? res.data : res;
      var info = isMap(body.vod_info) ? body.vod_info : body;
      var players = Array.isArray(body.vod_url_with_player) ? body.vod_url_with_player
        : (Array.isArray(info.vod_url_with_player) ? info.vod_url_with_player : []);
      var froms = [], urls = [];
      for (var i = 0; i < players.length; i++) {
        var pl = players[i];
        if (!isMap(pl) || !asText(pl.url)) continue;
        var pName = cleanFromName(pl.name || pl.code || ('线路' + (i + 1)));
        var rawEps = asText(pl.url).split('#');
        var eps = [];
        for (var j = 0; j < rawEps.length; j++) {
          var seg = rawEps[j].trim();
          if (!seg) continue;
          var pos = seg.indexOf('$');
          var epLabel = pos >= 0 ? seg.slice(0, pos).trim() : ('第' + (j + 1) + '集');
          var epLink = pos >= 0 ? seg.slice(pos + 1).trim() : seg;
          if (!epLink) continue;
          eps.push(cleanEpTitle(epLabel) + '$' + packEp({
            u: epLink,
            c: asText(pl.code),
            pa: asText(pl.parse_api),
            epa: asText(pl.extra_parse_api),
            h: isMap(pl.headers) ? pl.headers : null,
            ulf: Array.isArray(pl.un_link_features) ? pl.un_link_features : []
          }));
        }
        if (eps.length) {
          froms.push(pName);
          urls.push(eps.join('#'));
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.vod_name || info.name),
          vod_pic: sanitizePoster(info.vod_pic || info.pic, host + '/'),
          vod_remarks: asText(info.vod_remarks),
          vod_year: asText(info.vod_year),
          vod_area: asText(info.vod_area),
          vod_actor: asText(info.vod_actor),
          vod_director: asText(info.vod_director),
          vod_content: stripMarkup(info.vod_content || info.vod_blurb),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var spec = getState().spec;
      var ep = unpackEp(id) || { u: asText(id), c: '', pa: '', epa: '', h: null, ulf: [] };
      var targetUrl = asText(ep.u).trim();
      var headers = Object.assign({ 'User-Agent': asText(spec.user_agent || 'okhttp/4.12.0') }, sanitizeHeaders(ep.h));
      function matchesUnlinked(u) {
        if (!Array.isArray(ep.ulf)) return false;
        for (var i = 0; i < ep.ulf.length; i++) {
          var marker = asText(ep.ulf[i]).trim();
          if (marker && u.indexOf(marker) >= 0) return true;
        }
        return false;
      }
      if (isStreamUrl(targetUrl) && !matchesUnlinked(targetUrl)) {
        return { parse: 0, url: resolveEndpoint(targetUrl).url, header: headers };
      }
      try {
        var sec = rpcCall('secret_parse_api_url', { token: '', url: targetUrl, player_code: asText(ep.c) });
        var sd = sec.data;
        var su = isMap(sd) ? asText(sd.url) : (typeof sd === 'string' ? sd : '');
        if (/^https?:\/\//i.test(su)) return { parse: 0, url: resolveEndpoint(su).url, header: headers };
      } catch (_) {}
      var parsers = [asText(ep.pa), asText(ep.epa)].filter(function (x) { return /^https?:\/\//i.test(x); });
      for (var p = 0; p < parsers.length; p++) {
        var pr = fetchSoft(parsers[p] + encodeURIComponent(targetUrl), { headers: headers, timeout: 8000 });
        if (!pr || pr.code < 200 || pr.code >= 300) continue;
        var pj = parseJsonLenient(pr.content);
        var pu = isMap(pj) ? asText(pj.url || (isMap(pj.data) && pj.data.url)) : '';
        if (pu && !/^https?:\/\//i.test(pu) && asText(spec.parse_key)) {
          try { pu = aesCbcDec(pu, asText(spec.parse_key).slice(0, 16), asText(cfg.playerAesIv)); } catch (_) {}
        }
        if (/^https?:\/\//i.test(pu)) return { parse: 0, url: resolveEndpoint(pu).url, header: headers };
      }
      if (/^https?:\/\//i.test(targetUrl)) return { parse: 0, url: resolveEndpoint(targetUrl).url, header: headers };
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 2: wexguazi-v1 ----
  ADAPTERS['wexguazi-v1'] = function () {
    var hostPool = null;
    var activeHost = asText(cfg.defaultHost || cfg.host1 || cfg.origin).replace(/\/+$/, '');
    function orderedHosts() {
      if (!hostPool || (!bootstrapCache && cfg.apiTxt0)) {
        hostPool = collectCandidateHosts('guazi', [cfg.defaultHost, cfg.host1, cfg.host2, cfg.host3, cfg.host4]);
        if ((!activeHost || hostPool.indexOf(activeHost) < 0) && hostPool.length) activeHost = hostPool[0];
      }
      var list = [];
      if (activeHost && hostPool.indexOf(activeHost) >= 0) list.push(activeHost);
      for (var i = 0; i < hostPool.length; i++) {
        if (list.indexOf(hostPool[i]) < 0) list.push(hostPool[i]);
      }
      return list;
    }
    function randHex16Upper() { return randHex(16).toUpperCase(); }
    function javaStringHash(s) {
      var h = 0;
      for (var i = 0; i < s.length; i++) h = (Math.imul(h, 31) + s.charCodeAt(i)) | 0;
      return h;
    }
    var sessionKey = randHex16Upper();
    var sessionIv = randHex16Upper();
    var savedDev = local.get('wexguazi-v1', 'device');
    var devState;
    if (isMap(savedDev) && /^[A-F0-9]{40}$/.test(asText(savedDev.new_key)) && asText(savedDev.old_key)) {
      devState = savedDev;
    } else {
      var did = randHex16Upper();
      var drand = parseInt(randHex16Upper().slice(0, 8), 16);
      var dhash = javaStringHash(did);
      var wa = CryptoJS.lib.WordArray.create([
        Math.floor(Date.now() / 1000),
        drand,
        0x03000000 | ((dhash >>> 16) & 65535),
        (dhash & 65535) << 16
      ], 14);
      var sig = javaStringHash(CryptoJS.HmacSHA1(wa, asText(cfg.utdidKey)).toString(CryptoJS.enc.Base64));
      wa.concat(CryptoJS.lib.WordArray.create([sig], 4));
      devState = {
        new_key: sha1Digest(did + randHex16Upper()).toUpperCase(),
        old_key: wa.toString(CryptoJS.enc.Base64),
        token: '',
        registered: false
      };
      local.set('wexguazi-v1', 'device', devState);
    }
    function unwrapEnvelope(env) {
      if (!isMap(env) || Number(env.code) !== 200 || !isMap(env.data)) abort('drpy_source_unavailable');
      var data = env.data;
      try {
        var keys = JSON.parse(decodeB64(rsaPkcs1('decrypt', asText(cfg.privateKey), asText(data.keys))));
        var hexCipher = asText(data.response_key).replace(/\\/g, '').trim();
        var plain = CryptoJS.AES.decrypt(
          { ciphertext: CryptoJS.enc.Hex.parse(hexCipher) },
          CryptoJS.enc.Utf8.parse(asText(keys.key)),
          { iv: CryptoJS.enc.Utf8.parse(asText(keys.iv)), mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.Pkcs7 }
        ).toString(CryptoJS.enc.Utf8);
        var parsed = parseJsonLenient(plain);
        if (!isMap(parsed)) throw new Error('invalid');
        return parsed;
      } catch (_) {
        abort('drpy_source_response');
      }
    }
    function postApi(path, payload, explicitToken) {
      var token = explicitToken !== undefined ? explicitToken : asText(devState.token);
      var ts = String(Math.floor(Date.now() / 1000));
      var rsaKeys = rsaPkcs1('encrypt', asText(cfg.publicKey), encodeB64(JSON.stringify({ iv: sessionIv, key: sessionKey })));
      var encPayload = CryptoJS.AES.encrypt(
        JSON.stringify(payload),
        CryptoJS.enc.Utf8.parse(sessionKey),
        { iv: CryptoJS.enc.Utf8.parse(sessionIv), mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.Pkcs7 }
      ).ciphertext.toString().toUpperCase();
      var signBase = 'token_id=,token=' + token + ',phone_type=1,request_key=' + encPayload + ',app_id=1,time=' + ts + ',keys=' + rsaKeys + asText(cfg.signatureSuffix);
      var formFields = {
        token: token,
        token_id: '',
        phone_type: '1',
        time: ts,
        phone_model: asText(cfg.phoneModel),
        keys: rsaKeys,
        request_key: encPayload,
        signature: md5Digest(signBase).toUpperCase(),
        app_id: '1',
        ad_version: '1'
      };
      var formBody = Object.keys(formFields).map(function (k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(formFields[k]);
      }).join('&');
      var hdrs = {
        'User-Agent': asText(cfg.userAgent),
        Ver: asText(cfg.ver),
        Version: asText(cfg.version),
        'api-ver': asText(cfg.version),
        PackageName: asText(cfg.pkg),
        code: asText(cfg.code),
        lang: 'zh_cn',
        Referer: asText(cfg.defaultRef),
        'Content-Type': 'application/x-www-form-urlencoded'
      };
      var hitChallenge = false;
      var candidates = orderedHosts();
      for (var i = 0; i < candidates.length; i++) {
        var r = fetchSoft(candidates[i] + path, { method: 'POST', body: formBody, headers: hdrs, timeout: 6500 });
        if (softChallengeFlag) hitChallenge = true;
        if (r && r.code === 200) {
          var doc = parseJsonLenient(r.content);
          if (isMap(doc) && Number(doc.code) === 200) {
            activeHost = candidates[i];
            return unwrapEnvelope(doc);
          }
        }
      }
      abort(hitChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
    }
    function ensureAuth() {
      if (asText(devState.token)) return;
      var payload = { old_key: devState.old_key, new_key: devState.new_key };
      var firstTime = !devState.registered;
      if (firstTime) {
        devState.registered = true;
        local.set('wexguazi-v1', 'device', devState);
        payload.phone_type = 1;
        payload.code = '';
      }
      var doc = postApi('/App/Authentication/Device/' + (firstTime ? 'signUp' : 'signIn'), payload, '');
      if (!asText(doc.token)) abort('drpy_authentication_required');
      devState.token = asText(doc.token);
      local.set('wexguazi-v1', 'device', devState);
    }
    function mapCard(row, isHome) {
      if (!isMap(row)) return null;
      var id = asText(row.vod_id).trim();
      var name = asText(isHome ? (row.c_name || row.vod_name) : row.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(isHome ? (row.c_pic || row.vod_pic) : row.vod_pic, activeHost + '/'),
        vod_remarks: asText(isHome ? (row.new_continue || row.vod_scroe) : (row.vod_scroe || row.vod_title)).trim()
      };
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '动漫' },
          { type_id: '4', type_name: '综艺' },
          { type_id: '64', type_name: '短剧' },
          { type_id: '74', type_name: '漫剧' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var doc = postApi('/App/IndexList/index', { pid: '1' });
      var groups = Array.isArray(doc.list) ? doc.list : [];
      var list = [];
      for (var i = 0; i < groups.length; i++) {
        var rows = isMap(groups[i]) && Array.isArray(groups[i].list) ? groups[i].list : [];
        for (var j = 0; j < rows.length; j++) {
          var card = mapCard(rows[j], true);
          if (card) list.push(card);
        }
      }
      return { list: list };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      ensureAuth();
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var subIds = { '1': '5', '2': '12', '3': '30', '4': '22' };
      var doc = postApi('/App/IndexList/indexList', {
        area: asText(ext.area || '0'),
        sub: subIds[asText(tid)] || '0',
        year: asText(ext.year || '0'),
        pageSize: '30',
        sort: 'd_id',
        page: String(page),
        tid: asText(tid)
      });
      var list = (Array.isArray(doc.list) ? doc.list : []).map(function (r) { return mapCard(r, false); }).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 30, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      if (Number(pg) > 1) return { page: Number(pg), pagecount: 1, limit: 30, total: 0, list: [] };
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(30);
      ensureAuth();
      var doc = postApi('/App/Index/findMoreVod', { keywords: kw, order_val: '1' });
      var list = (Array.isArray(doc.list) ? doc.list : []).map(function (r) { return mapCard(r, false); }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 30, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      ensureAuth();
      var infoDoc = postApi('/App/IndexPlay/playInfo', {
        token_id: '',
        vod_id: asText(vid),
        mobile_time: String(Math.floor(Date.now() / 1000)),
        token: asText(devState.token)
      });
      var info = isMap(infoDoc.vodInfo) ? infoDoc.vodInfo : infoDoc;
      var vurlDoc = postApi('/App/Resource/Vurl/show', { vurl_cloud_id: '2', vod_d_id: asText(vid) });
      var rows = Array.isArray(vurlDoc.list) ? vurlDoc.list : [];
      var eps = [];
      var resolutions = ['1080', '720', '480'];
      for (var i = 0; i < rows.length; i++) {
        var row = rows[i];
        var play = isMap(row && row.play) ? row.play : {};
        var paramStr = '';
        for (var q = 0; q < resolutions.length; q++) {
          if (isMap(play[resolutions[q]]) && asText(play[resolutions[q]].param)) {
            paramStr = asText(play[resolutions[q]].param);
            break;
          }
        }
        if (!paramStr) continue;
        var kv = {};
        var pairs = paramStr.split('?').pop().split('&');
        for (var k = 0; k < pairs.length; k++) {
          var eq = pairs[k].indexOf('=');
          if (eq > 0) kv[pairs[k].slice(0, eq)] = decodeURIComponent(pairs[k].slice(eq + 1));
        }
        if (!kv.vurl_id) continue;
        eps.push(cleanEpTitle(row.title || ('第' + (i + 1) + '集')) + '$' + packEp({
          domain_type: asText(kv.domain_type || '1'),
          vod_id: asText(kv.vod_d_id || vid),
          type: asText(kv.type || '1'),
          resolution: asText(kv.resolution || '1080'),
          vurl_id: asText(kv.vurl_id)
        }));
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.vod_name),
          vod_pic: sanitizePoster(info.vod_pic, activeHost + '/'),
          vod_year: asText(info.vod_year),
          vod_area: asText(info.vod_area),
          vod_remarks: asText(info.vod_title),
          vod_actor: asText(info.vod_actor),
          vod_director: asText(info.vod_director),
          vod_content: stripMarkup(info.vod_blurb || info.vod_content || '内详'),
          vod_play_from: eps.length ? '专线播放' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var ep = unpackEp(id);
      if (!ep) abort('drpy_media_unresolved');
      ensureAuth();
      var doc = postApi('/App/Resource/VurlDetail/showOne', ep);
      var u = asText(doc.url).trim();
      if (!u) abort('drpy_media_unresolved');
      return {
        parse: 0,
        url: resolveEndpoint(u, activeHost + '/').url,
        header: { 'User-Agent': asText(cfg.playUa), Referer: asText(cfg.defaultRef) }
      };
    };
  };

  // ---- Adapter 3: wexduboku-v1 ----
  ADAPTERS['wexduboku-v1'] = function () {
    var baseHost = asText(cfg.defaultHost).replace(/\/+$/, '');
    function decodeObfuscatedId(raw) {
      var s = asText(raw).trim();
      if (!s || /^https?:\/\/|^\//i.test(s)) return s;
      var rev = '';
      for (var i = 0; i < s.length; i += 10) {
        rev += s.slice(i, i + 10).split('').reverse().join('');
      }
      try { return decodeB64(rev.replace(/\./g, '=')); } catch (_) { return s; }
    }
    function createLcg(seed) {
      var mask = (1n << 48n) - 1n;
      var state = (BigInt(seed) ^ 0x5DEECE66Dn) & mask;
      function nextBits(bits) {
        state = (state * 0x5DEECE66Dn + 0xBn) & mask;
        return Number(state >> BigInt(48 - bits));
      }
      return {
        nextInt: function (bound) {
          if ((bound & -bound) === bound) return Number((BigInt(bound) * BigInt(nextBits(31))) >> 31n);
          var bits, val;
          do {
            bits = nextBits(31);
            val = bits % bound;
          } while (bits - val + (bound - 1) < 0);
          return val;
        }
      };
    }
    function sampleChars(len, seed, alphabet) {
      var lcg = createLcg(seed);
      var out = '';
      for (var i = 0; i < len; i++) out += alphabet.charAt(lcg.nextInt(alphabet.length));
      return out;
    }
    function buildAuthQuery() {
      var nowMs = Date.now();
      var sec = BigInt(Math.floor(nowMs / 1000));
      var r = createLcg(sec).nextInt(800000000) + 100000000;
      var partA = String(r) + String(900000000 - (r - 100000000));
      var partB = String(nowMs);
      var maxLen = Math.max(partA.length, partB.length);
      var interleaved = '';
      for (var i = 0; i < maxLen; i++) {
        if (i < partA.length) interleaved += partA.charAt(i);
        if (i < partB.length) interleaved += partB.charAt(i);
      }
      var ssid = encodeB64(interleaved).replace(/=/g, '.');
      var sign = sampleChars(60, sec + sec + 60n, asText(cfg.alphabetPlain));
      var token = sampleChars(38, sec + sec + 38n, asText(cfg.alphabetShifted));
      return 'sign=' + encodeURIComponent(sign) + '&token=' + encodeURIComponent(token) + '&ssid=' + encodeURIComponent(ssid);
    }
    function apiGet(pathOrUrl) {
      var p = asText(pathOrUrl);
      var sep = p.indexOf('?') >= 0 ? '&' : '?';
      var full = /^https?:\/\//i.test(p)
        ? (p + sep + buildAuthQuery())
        : (baseHost + (p.charAt(0) === '/' ? '' : '/') + p + sep + buildAuthQuery());
      var r = fetchStrict(full, { headers: { 'User-Agent': asText(cfg.userAgent), Referer: asText(cfg.apiReferer) } });
      var doc = parseJsonLenient(r.content);
      if (!doc) abort('drpy_source_response');
      return doc;
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = decodeObfuscatedId(it.DId || it.Id || it.vod_id);
      var name = asText(it.Name || it.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(decodeObfuscatedId(it.TnId || it.Pic || it.vod_pic), baseHost + '/'),
        vod_remarks: asText(it.Tag || it.Rating || it.Remarks).trim()
      };
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '2', type_name: '连续剧' },
          { type_id: '13', type_name: '陆剧' },
          { type_id: '15', type_name: '日韩剧' },
          { type_id: '20', type_name: '港剧' },
          { type_id: '14', type_name: '台泰剧' },
          { type_id: '1', type_name: '电影' },
          { type_id: '3', type_name: '综艺' },
          { type_id: '4', type_name: '动漫' },
          { type_id: '21', type_name: '短剧' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var doc = apiGet('/home');
      var out = [];
      if (Array.isArray(doc)) {
        for (var i = 0; i < doc.length; i++) {
          var rows = isMap(doc[i]) && Array.isArray(doc[i].VodList) ? doc[i].VodList : [];
          for (var j = 0; j < rows.length; j++) {
            var c = mapCard(rows[j]);
            if (c) out.push(c);
          }
        }
      } else if (isMap(doc) && Array.isArray(doc.VodList)) {
        out = doc.VodList.map(mapCard).filter(Boolean);
      }
      return { list: out };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var cid = asText(ext.cateId || tid);
      var path = '/vodshow/' + cid + '-' + asText(ext.area) + '-' + asText(ext.by) + '-' + asText(ext.class) + '-' + asText(ext.lang) + '----' + (page > 1 ? String(page) : '') + '---' + asText(ext.year);
      var doc = apiGet(path);
      var arr = isMap(doc) && Array.isArray(doc.VodList) ? doc.VodList : (Array.isArray(doc) ? doc : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var doc = apiGet('/vodsearch?wd=' + encodeURIComponent(kw));
      var arr = isMap(doc) && Array.isArray(doc.VodList) ? doc.VodList : (Array.isArray(doc) ? doc : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var doc = apiGet(asText(vid));
      var pl = Array.isArray(doc.Playlist) ? doc.Playlist : [];
      var eps = [];
      for (var i = 0; i < pl.length; i++) {
        var row = pl[i];
        var epId = decodeObfuscatedId(row && row.VId);
        if (!epId) continue;
        eps.push(cleanEpTitle(row.EpisodeName || ('第' + (i + 1) + '集')) + '$' + epId);
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(doc.Name),
          vod_pic: sanitizePoster(decodeObfuscatedId(doc.TnId), baseHost + '/'),
          vod_year: asText(doc.ReleaseYear),
          vod_area: asText(doc.Region),
          vod_actor: Array.isArray(doc.Actor) ? doc.Actor.join(',') : asText(doc.Actor),
          vod_director: Array.isArray(doc.Director) ? doc.Director.join(',') : asText(doc.Director),
          vod_content: stripMarkup(doc.Description),
          vod_play_from: eps.length ? '独播专线' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var doc = apiGet(asText(id));
      var stream = decodeObfuscatedId(doc.HId || doc.Url || doc.url);
      if (!stream) abort('drpy_media_unresolved');
      return {
        parse: 0,
        url: resolveEndpoint(stream, baseHost + '/').url,
        header: { 'User-Agent': asText(cfg.userAgent), Origin: asText(cfg.playOrigin), Referer: asText(cfg.playReferer) }
      };
    };
  };

  // ---- Adapter 4: wexwencai-v1 ----
  ADAPTERS['wexwencai-v1'] = function () {
    var baseHost = collectCandidateHosts('', [cfg.defaultHost])[0];
    var devId = randUuid();
    function signedGet(path, params) {
      var p = isMap(params) ? params : {};
      var keys = Object.keys(p).filter(function (k) { return p[k] !== undefined && p[k] !== null && asText(p[k]) !== ''; }).sort();
      var rawPairs = [], encPairs = [];
      for (var i = 0; i < keys.length; i++) {
        var k = keys[i], v = asText(p[k]);
        rawPairs.push(k + '=' + v);
        encPairs.push(encodeURIComponent(k) + '=' + encodeURIComponent(v));
      }
      var ts = String(Date.now());
      var sign = sha1Digest(md5Digest((rawPairs.length ? (rawPairs.join('&') + '&') : '') + asText(cfg.signKeyPrefix) + ts));
      var url = baseHost + path + (encPairs.length ? ('?' + encPairs.join('&')) : '');
      var r = fetchStrict(url, {
        headers: {
          Accept: 'application/json, text/plain, */*',
          'User-Agent': asText(cfg.userAgent),
          'client-type': '1',
          deviceId: devId,
          t: ts,
          sign: sign,
          Referer: asText(cfg.referer || (baseHost + '/'))
        }
      });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return doc.data !== undefined ? doc.data : doc;
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = asText(it.vodId || it.id).trim();
      var name = asText(it.vodName || it.title).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vodPic || it.pic, baseHost + '/'),
        vod_remarks: asText(it.vodVersion || it.vodRemarks || it.remarks).trim()
      };
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '综艺' },
          { type_id: '4', type_name: '动漫' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var d = signedGet('/api/mw-movie/anonymous/home/hotSearch', {});
      var arr = Array.isArray(d) ? d : (isMap(d) && Array.isArray(d.list) ? d.list : []);
      return { list: arr.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var d = signedGet('/api/mw-movie/anonymous/video/list', {
        area: asText(ext.area),
        pageNum: String(page),
        type1: asText(tid),
        year: asText(ext.year)
      });
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 15, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(8);
      var page = Math.max(1, Number(pg) || 1);
      var d = signedGet('/api/mw-movie/anonymous/video/searchByWord', { keyword: kw, pageNum: String(page), pageSize: '8' });
      var arr = isMap(d) && isMap(d.result) && Array.isArray(d.result.list) ? d.result.list
        : (isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []));
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 8 ? page + 1 : page, limit: 8, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = signedGet('/api/mw-movie/anonymous/video/detail', { id: asText(vid) });
      var rows = Array.isArray(d.episodeList) ? d.episodeList : [];
      var eps = [];
      for (var i = 0; i < rows.length; i++) {
        var ep = rows[i];
        var nid = asText(ep && (ep.nid !== undefined ? ep.nid : ep.id)).trim();
        if (!nid) continue;
        eps.push(cleanEpTitle(ep.name || ('第' + (i + 1) + '集')) + '$' + asText(vid) + '|||' + nid);
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.vodName),
          vod_pic: sanitizePoster(d.vodPic, baseHost + '/'),
          vod_remarks: asText(d.vodVersion || d.vodRemarks),
          vod_year: asText(d.vodPubdate || d.vodYear),
          vod_area: asText(d.vodArea),
          vod_actor: asText(d.vodActor),
          vod_director: asText(d.vodDirector),
          vod_content: stripMarkup(d.vodContent || d.vodBlurb),
          vod_play_from: eps.length ? '文才专线' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var parts = asText(id).split('|||');
      if (parts.length < 2) abort('drpy_media_unresolved');
      var d = signedGet('/api/mw-movie/anonymous/v2/video/episode/url', { id: parts[0], nid: parts[1] });
      var list = isMap(d) && Array.isArray(d.list) ? d.list : [];
      var u = list.length && isMap(list[0]) ? asText(list[0].url) : asText(d.url);
      if (!u) abort('drpy_media_unresolved');
      return {
        parse: 0,
        url: resolveEndpoint(u, baseHost + '/').url,
        header: { 'User-Agent': asText(cfg.userAgent), Referer: asText(cfg.referer || (baseHost + '/')) }
      };
    };
  };

  // ---- Adapter 5: wexfengye-v1 ----
  ADAPTERS['wexfengye-v1'] = function () {
    var hostPool = null;
    var activeHost = asText(cfg.defaultHost || cfg.host0 || cfg.host1 || cfg.origin).replace(/\/+$/, '');
    var baseHeaders = { 'User-Agent': asText(cfg.userAgent), Referer: activeHost + '/' };
    function orderedHosts() {
      if (!hostPool || (!bootstrapCache && cfg.apiTxt0)) {
        hostPool = collectCandidateHosts(['fengye', 'xfy', 'xiaofeng'], [cfg.defaultHost, cfg.host0, cfg.host1]);
        if ((!activeHost || hostPool.indexOf(activeHost) < 0) && hostPool.length) {
          activeHost = hostPool[0];
          baseHeaders.Referer = activeHost + '/';
        }
      }
      var list = [];
      if (activeHost && hostPool.indexOf(activeHost) >= 0) list.push(activeHost);
      for (var i = 0; i < hostPool.length; i++) {
        if (list.indexOf(hostPool[i]) < 0) list.push(hostPool[i]);
      }
      return list;
    }
    function fetchPage(path, allowEmpty) {
      var hitChallenge = false;
      var candidates = orderedHosts();
      for (var i = 0; i < candidates.length; i++) {
        var r = fetchSoft(candidates[i] + path, {
          headers: { 'User-Agent': asText(cfg.userAgent), Referer: candidates[i] + '/' },
          timeout: 6500
        });
        if (softChallengeFlag) hitChallenge = true;
        if (r && r.code >= 200 && r.code < 400 && asText(r.content)) {
          activeHost = candidates[i];
          baseHeaders.Referer = activeHost + '/';
          return r.content;
        }
      }
      if (allowEmpty) return '';
      abort(hitChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
    }
    function extractHtmlCards(html) {
      var list = [], seen = {};
      var re = /<a[^>]+href=["'](\/detail\/(\d+)\.html)["'][^>]*>([\s\S]*?)<\/a>/gi;
      var m;
      while ((m = re.exec(html)) !== null) {
        var id = m[2];
        if (seen[id]) continue;
        var inner = m[3];
        var title = (/title=["']([^"']+)["']/i.exec(m[0]) || /alt=["']([^"']+)["']/i.exec(inner) || [])[1] || stripMarkup(inner);
        title = stripMarkup(title);
        if (!title) continue;
        seen[id] = true;
        var pic = (/(?:data-original|data-src|src)=["']([^"']+)["']/i.exec(inner) || [])[1] || '';
        list.push({ vod_id: id, vod_name: title, vod_pic: sanitizePoster(pic, activeHost + '/'), vod_remarks: '' });
      }
      return list;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '综艺' },
          { type_id: '4', type_name: '动漫' },
          { type_id: '5', type_name: '短剧' },
          { type_id: 'qq', type_name: '腾讯SVIP' },
          { type_id: 'youku', type_name: '优酷SVIP' },
          { type_id: 'bli', type_name: 'B站SVIP' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      return { list: extractHtmlCards(fetchPage('/')) };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var list = [];
      if (/^\d+$/.test(asText(tid))) {
        var raw = fetchPage('/index.php/ajax/data?mid=1&tid=' + encodeURIComponent(asText(tid)) + '&page=' + page + '&limit=24');
        var doc = parseJsonLenient(raw);
        if (isMap(doc) && Array.isArray(doc.list)) {
          list = doc.list.map(function (it) {
            if (!isMap(it) || !it.vod_id || !it.vod_name) return null;
            return {
              vod_id: asText(it.vod_id),
              vod_name: asText(it.vod_name),
              vod_pic: sanitizePoster(it.vod_pic, activeHost + '/'),
              vod_remarks: asText(it.vod_remarks)
            };
          }).filter(Boolean);
        }
        if (!list.length) list = extractHtmlCards(fetchPage('/type/' + asText(tid) + '-' + page + '.html'));
      } else {
        list = extractHtmlCards(fetchPage('/label/' + encodeURIComponent(asText(tid)) + '/page/' + page + '.html'));
      }
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var raw = fetchPage('/index.php/ajax/suggest?mid=1&wd=' + encodeURIComponent(kw) + '&limit=30', true);
      var doc = raw ? parseJsonLenient(raw) : null;
      var list = [];
      if (isMap(doc) && Array.isArray(doc.list)) {
        list = doc.list.map(function (it) {
          if (!isMap(it) || !it.id || !it.name) return null;
          return { vod_id: asText(it.id), vod_name: asText(it.name), vod_pic: sanitizePoster(it.pic, activeHost + '/'), vod_remarks: '' };
        }).filter(Boolean);
      }
      if (!list.length) {
        var html = fetchPage('/search/-------------.html?wd=' + encodeURIComponent(kw), true) ||
          fetchPage('/vodsearch/-------------.html?wd=' + encodeURIComponent(kw));
        list = extractHtmlCards(html);
      }
      return { page: 1, pagecount: 1, limit: 30, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var idNum = asText(vid).replace(/\D+/g, '') || asText(vid);
      var html = fetchPage('/detail/' + idNum + '.html');
      var title = normalizeTitle(pdfh(html, 'h1--span--small--em&&Text') || pdfh(html, 'h1&&Text') || pdfh(html, 'title&&Text'));
      var pic = sanitizePoster(
        pdfh(html, '.module-item-pic img&&data-original') ||
        pdfh(html, '.module-item-pic img&&data-src') ||
        pdfh(html, '.module-item-pic img&&src') ||
        pdfh(html, '.detail-pic img&&data-original') ||
        pdfh(html, '.detail-pic img&&data-src') ||
        pdfh(html, '.detail-pic img&&src') ||
        pdfh(html, '.vod-pic img&&data-original') ||
        pdfh(html, '.vod-pic img&&data-src') ||
        pdfh(html, '.vod-pic img&&src') ||
        pdfh(html, '.lazyload&&data-original') ||
        pdfh(html, 'meta[property="og:image"]&&content'),
        activeHost + '/'
      );
      var tabLabels = pdfa(html, '.module-tab-item, .nav-tabs li a').map(function (t) { return stripMarkup(t); }).filter(Boolean);
      var grouped = {}, seq = [];
      var re = /<a[^>]+href=["'](\/play\/(\d+)-(\d+)-(\d+)\.html)["'][^>]*>([\s\S]*?)<\/a>/gi;
      var m;
      while ((m = re.exec(html)) !== null) {
        var sid = m[3];
        if (!grouped[sid]) { grouped[sid] = []; seq.push(sid); }
        var label = stripMarkup(m[5]) || ('第' + m[4] + '集');
        grouped[sid].push(cleanEpTitle(label) + '$' + m[1]);
      }
      var froms = [], urls = [];
      for (var i = 0; i < seq.length; i++) {
        froms.push(tabLabels[i] || ('线路' + (i + 1)));
        urls.push(grouped[seq[i]].join('#'));
      }
      return {
        list: [{
          vod_id: idNum,
          vod_name: title || idNum,
          vod_pic: pic,
          vod_content: stripMarkup(pdfh(html, '.module-info-introduction-content&&Text') || pdfh(html, '.sketch&&Text')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var html = fetchPage(asText(id));
      var m = /player_aaaa\s*=\s*(\{[\s\S]*?\})\s*</i.exec(html);
      if (!m) abort('drpy_media_unresolved');
      var pj = parseJsonLenient(m[1]);
      if (!isMap(pj) || !asText(pj.url)) abort('drpy_media_unresolved');
      var u = asText(pj.url).trim();
      if (Number(pj.encrypt) === 1) u = unescape(u);
      else if (Number(pj.encrypt) === 2) u = unescape(decodeB64(u));
      if (isStreamUrl(u)) return { parse: 0, url: resolveEndpoint(u, activeHost + '/').url, header: baseHeaders };
      var from = asText(pj.from);
      var parserBase = /^JD/i.test(from) ? asText(cfg.playerJdBase) : (/^co/i.test(from) ? asText(cfg.playerCoBase) : '');
      if (parserBase) {
        var pr = fetchSoft(parserBase + '?url=' + encodeURIComponent(u), {
          headers: { 'User-Agent': asText(cfg.userAgent), Referer: activeHost + '/' },
          timeout: 9000
        });
        if (pr && asText(pr.content)) {
          var hit = /["'](https?:\/\/[^"'\s]+\.(?:m3u8|mp4)[^"'\s]*)["']/i.exec(pr.content);
          if (hit) return { parse: 0, url: resolveEndpoint(hit[1]).url, header: { 'User-Agent': asText(cfg.userAgent), Referer: parserBase } };
        }
      }
      if (/^https?:\/\//i.test(u)) return { parse: 0, url: resolveEndpoint(u).url, header: baseHeaders };
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 6: wexjianpian-v1 ----
  ADAPTERS['wexjianpian-v1'] = function () {
    var cachedHost = local.get('wexjianpian-v1', 'host');
    var activeHost = isMap(cachedHost) && Number(cachedHost.exp) > Date.now() && asText(cachedHost.url) ? asText(cachedHost.url) : '';
    var candidates = [];
    function pushCandidate(raw) {
      var h = asText(raw).trim().replace(/\/+$/, '');
      if (/^https?:\/\/[^/?#@]+$/i.test(h) && candidates.indexOf(h) < 0) candidates.push(h);
    }
    if (activeHost) pushCandidate(activeHost);
    if (!activeHost) {
      var dnsResp = fetchSoft(asText(cfg.alidnsUrl), { headers: { Accept: 'application/json' }, timeout: 5000 });
      if (dnsResp && dnsResp.code === 200) {
        var dnsDoc = parseJsonLenient(dnsResp.content);
        var answers = isMap(dnsDoc) && Array.isArray(dnsDoc.Answer) ? dnsDoc.Answer : [];
        for (var i = 0; i < answers.length; i++) {
          var tokens = asText(answers[i] && answers[i].data).replace(/"/g, '').split(',');
          for (var j = 0; j < tokens.length; j++) {
            var domain = asText(tokens[j]).trim();
            if (domain && /^[a-z0-9.-]+\.[a-z]{2,}$/i.test(domain)) pushCandidate(asText(cfg.hostPrefix) + domain);
          }
        }
      }
    }
    pushCandidate(asText(cfg.defaultHost));
    if (!activeHost) activeHost = candidates[0] || asText(cfg.defaultHost).replace(/\/+$/, '');

    function apiGet(path) {
      var order = [activeHost].concat(candidates.filter(function (c) { return c && c !== activeHost; }));
      var hitChallenge = false;
      for (var i = 0; i < order.length; i++) {
        var h = order[i];
        if (!h) continue;
        var r = fetchSoft(h + path, {
          headers: { 'User-Agent': asText(cfg.userAgent), Referer: h, Accept: 'application/json,*/*' },
          timeout: 5000
        });
        if (softChallengeFlag) hitChallenge = true;
        if (r && r.code >= 200 && r.code < 300) {
          var doc = parseJsonLenient(r.content);
          if (isMap(doc)) {
            if (activeHost !== h) {
              activeHost = h;
              local.set('wexjianpian-v1', 'host', { url: activeHost, exp: Date.now() + 30 * 60 * 1000 });
            }
            return doc.data !== undefined ? doc.data : doc;
          }
        }
      }
      abort(hitChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = asText(it.id || it.vod_id).trim();
      var name = asText(it.title || it.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.path || it.thumbnail || it.pic, activeHost + '/'),
        vod_remarks: asText(it.mask || (it.playlist && it.playlist.title) || it.score).trim()
      };
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '动漫' },
          { type_id: '4', type_name: '综艺' },
          { type_id: '50', type_name: '纪录片' },
          { type_id: '99', type_name: 'Netflix' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var d = apiGet('/api/slide/list?pos_id=88');
      var arr = Array.isArray(d) ? d : (isMap(d) && Array.isArray(d.list) ? d.list : []);
      return { list: arr.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var t = asText(tid);
      var path = (t === '50' || t === '99' || t === '111')
        ? ('/api/dyTag/list?category_id=' + encodeURIComponent(t) + '&page=' + page)
        : ('/api/crumb/list?fcate_pid=' + encodeURIComponent(t) + '&area=' + encodeURIComponent(asText(ext.area || '0')) + '&year=' + encodeURIComponent(asText(ext.year || '0')) + '&type=0&sort=' + encodeURIComponent(asText(ext.by || 'updata')) + '&page=' + page + '&category_id=');
      var d = apiGet(path);
      var flat = [];
      if (Array.isArray(d)) {
        for (var i = 0; i < d.length; i++) {
          if (isMap(d[i]) && Array.isArray(d[i].dataList)) flat = flat.concat(d[i].dataList);
          else flat.push(d[i]);
        }
      } else if (isMap(d) && Array.isArray(d.list)) {
        flat = d.list;
      }
      var list = flat.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 15 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var d = apiGet('/api/v2/search/videoV2?key=' + encodeURIComponent(kw) + '&category_id=88&page=' + page + '&pageSize=20');
      var arr = Array.isArray(d) ? d : (isMap(d) && Array.isArray(d.data) ? d.data : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = apiGet('/api/video/detailv2?id=' + encodeURIComponent(asText(vid)));
      var groups = Array.isArray(d.source_list_source) ? d.source_list_source : [];
      var froms = [], urls = [];
      for (var i = 0; i < groups.length; i++) {
        var grp = groups[i];
        var items = isMap(grp) && Array.isArray(grp.source_list) ? grp.source_list : [];
        var eps = [];
        for (var j = 0; j < items.length; j++) {
          var ep = items[j];
          var u = asText(ep && ep.url).trim();
          if (!u) continue;
          eps.push(cleanEpTitle(ep.source_name || ('第' + (j + 1) + '集')) + '$' + u);
        }
        if (eps.length) {
          froms.push(cleanFromName(grp.name || ('线路' + (i + 1))));
          urls.push(eps.join('#'));
        }
      }
      function joinPeople(val) {
        if (!Array.isArray(val)) return asText(val);
        return val.map(function (x) { return isMap(x) ? asText(x.name) : asText(x); }).filter(Boolean).join(',');
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.title),
          vod_pic: sanitizePoster(d.thumbnail || d.path, activeHost + '/'),
          vod_remarks: asText(d.mask),
          vod_year: isMap(d.year) ? asText(d.year.title) : asText(d.year),
          vod_area: isMap(d.area) ? asText(d.area.title) : asText(d.area),
          vod_actor: joinPeople(d.actors),
          vod_director: joinPeople(d.directors),
          vod_content: stripMarkup(d.description),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id), activeHost + '/').url, header: { 'User-Agent': asText(cfg.userAgent) } };
    };
  };

  // ---- Adapter 7: wexjuxiafan-v1 ----
  ADAPTERS['wexjuxiafan-v1'] = function () {
    var hosts = collectCandidateHosts('', [cfg.defaultHost, cfg.host1, cfg.host2, cfg.host3, cfg.host4, cfg.host5, cfg.host6, cfg.host7]);
    var activeHost = hosts[0];
    function signPayload(params) {
      var p = Object.assign({}, params, { timestamp: String(Math.floor(Date.now() / 1000)) });
      var keys = Object.keys(p).filter(function (k) { return p[k] !== undefined && p[k] !== null && asText(p[k]) !== ''; }).sort();
      var canonical = keys.map(function (k) { return k + '=' + asText(p[k]); }).join('&');
      p.datasign = aesEcbEnc(canonical, asText(cfg.aesKey));
      return p;
    }
    function decodeResp(text) {
      var doc = parseJsonLenient(text);
      if (isMap(doc)) {
        if (typeof doc.data === 'string' && doc.data.length > 16 && doc.data.indexOf('{') !== 0 && doc.data.indexOf('[') !== 0) {
          try {
            var inner = parseJsonLenient(aesEcbDec(doc.data, asText(cfg.aesKey)));
            if (inner !== null) return inner;
          } catch (_) {}
        }
        return doc.data !== undefined ? doc.data : doc;
      }
      try {
        var plain = parseJsonLenient(aesEcbDec(text, asText(cfg.aesKey)));
        if (isMap(plain)) return plain.data !== undefined ? plain.data : plain;
      } catch (_) {}
      return null;
    }
    function apiPost(path, params, formEncoded) {
      var signed = signPayload(params || {});
      var body = formEncoded
        ? Object.keys(signed).map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(asText(signed[k])); }).join('&')
        : JSON.stringify(signed);
      var contentType = formEncoded ? 'application/x-www-form-urlencoded' : 'application/json; charset=utf-8';
      var hitChallenge = false;
      var deadline = Date.now() + 9500;
      for (var i = 0; i < hosts.length; i++) {
        var remain = deadline - Date.now();
        if (remain < 900) break;
        var r = fetchSoft(hosts[i] + path, {
          method: 'POST',
          body: body,
          headers: { 'User-Agent': asText(cfg.userAgent), 'Content-Type': contentType },
          timeout: Math.min(3500, remain)
        });
        if (softChallengeFlag) hitChallenge = true;
        if (r && r.code >= 200 && r.code < 300) {
          var dec = decodeResp(r.content);
          if (dec !== null) { activeHost = hosts[i]; return dec; }
        }
      }
      abort(hitChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = asText(it.vodId || it.id || it.vod_id).trim();
      var name = asText(it.vodName || it.name || it.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vodPic || it.pic || it.vod_pic, activeHost + '/'),
        vod_remarks: asText(it.vodRemarks || it.remarks || it.vod_remarks).trim()
      };
    }
    function extractRecords(d) {
      return isMap(d) && Array.isArray(d.records) ? d.records
        : (isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []));
    }

    __drpy.home = function () {
      var d = apiPost('/api/v1/video/classifies', {}, false);
      var arr = Array.isArray(d) ? d : (isMap(d) && Array.isArray(d.list) ? d.list : []);
      var classes = [];
      for (var i = 0; i < arr.length; i++) {
        var tid = asText(arr[i] && (arr[i].typeId || arr[i].id || arr[i].type_id)).trim();
        var tname = asText(arr[i] && (arr[i].typeName || arr[i].name || arr[i].type_name)).trim();
        if (!tid || !tname || tid === '22023') continue;
        classes.push({ type_id: tid, type_name: tname });
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      return { list: extractRecords(apiPost('/api/v1/video/index', { pageNum: 1, typeId: 22016 }, false)).map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var d = apiPost('/api/v1/video/index', {
        pageNum: page,
        typeId: Number(tid) || tid,
        area: asText(ext.area),
        class: asText(ext.class),
        year: asText(ext.year)
      }, false);
      var list = extractRecords(d).map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var d = apiPost('/api/v1/video/search', { keyword: kw, pageNum: page, typeId: 0 }, false);
      var list = extractRecords(d).map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = apiPost('/api/v1/video/videoDetails', { id: asText(vid) }, true);
      var sources = Array.isArray(d.playerSource) ? d.playerSource : (Array.isArray(d.vodPlayList) ? d.vodPlayList : []);
      var froms = [], urls = [];
      for (var i = 0; i < sources.length; i++) {
        var src = sources[i];
        var code = asText(src && (src.from || src.playerCode || src.code || ('线路' + (i + 1))));
        var epRows = Array.isArray(src && src.episodes) ? src.episodes : (Array.isArray(src && src.urls) ? src.urls : []);
        var eps = [];
        for (var j = 0; j < epRows.length; j++) {
          var ep = epRows[j];
          var u = asText(ep && (ep.url || ep.code || ep.playUrl)).trim();
          if (!u) continue;
          eps.push(cleanEpTitle(ep.name || ep.title || ('第' + (j + 1) + '集')) + '$' + packEp({ f: code, u: u }));
        }
        if (eps.length) {
          froms.push(cleanFromName(src.name || code));
          urls.push(eps.join('#'));
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.vodName || d.name),
          vod_pic: sanitizePoster(d.vodPic || d.pic, activeHost + '/'),
          vod_remarks: asText(d.vodRemarks || d.remarks),
          vod_year: asText(d.vodYear || d.year),
          vod_area: asText(d.vodArea || d.area),
          vod_actor: asText(d.vodActor || d.actor),
          vod_director: asText(d.vodDirector || d.director),
          vod_content: stripMarkup(d.vodContent || d.vodBlurb || d.content),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var ep = unpackEp(id) || { f: asText(flag), u: asText(id) };
      if (isStreamUrl(ep.u)) return { parse: 0, url: resolveEndpoint(ep.u, activeHost + '/').url, header: { 'User-Agent': asText(cfg.userAgent) } };
      var d = apiPost('/api/v1/player/analysisUrl', { from: asText(ep.f), code: asText(ep.u) }, true);
      var u = isMap(d) ? asText(d.url) : asText(d);
      if (!u) abort('drpy_media_unresolved');
      return { parse: 0, url: resolveEndpoint(u, activeHost + '/').url, header: { 'User-Agent': asText(cfg.userAgent) } };
    };
  };

  // ---- Adapter 8: wexrebo-v1 ----
  ADAPTERS['wexrebo-v1'] = function () {
    var boundary = (/boundary=([^\s;]+)/i.exec(asText(cfg.multipartType)) || [])[1] || '----KinoWexBoundary';
    function postMultipart(url, fields) {
      var ts = String(Math.floor(Date.now() / 1000));
      var form = Object.assign({}, fields || {}, { timestamp: ts, sign: md5Digest(asText(cfg.signSecret) + ts) });
      var lines = [];
      var keys = Object.keys(form);
      for (var i = 0; i < keys.length; i++) {
        lines.push('--' + boundary);
        lines.push('Content-Disposition: form-data; name="' + keys[i] + '"');
        lines.push('');
        lines.push(asText(form[keys[i]]));
      }
      lines.push('--' + boundary + '--');
      lines.push('');
      var r = fetchStrict(url, {
        method: 'POST',
        headers: { 'User-Agent': asText(cfg.apiUa), 'Content-Type': 'multipart/form-data; boundary=' + boundary },
        body: lines.join('\r\n')
      });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return doc.data !== undefined ? doc.data : doc;
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = asText(it.vod_id || it.id).trim();
      var name = asText(it.vod_name || it.name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vod_pic || it.vod_pic_thumb, cfg.origin + '/'),
        vod_remarks: asText(it.vod_remarks).trim()
      };
    }

    __drpy.home = function () {
      var d = postMultipart(asText(cfg.topTypeUrl), {});
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var classes = [];
      for (var i = 0; i < arr.length; i++) {
        var tid = asText(arr[i] && arr[i].type_id).trim();
        var tname = asText(arr[i] && arr[i].type_name).trim();
        if (tid && tname) classes.push({ type_id: tid, type_name: tname });
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      var d = postMultipart(asText(cfg.typeSearchUrl), { type_id: '1', page: '1' });
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      return { list: arr.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var d = postMultipart(asText(cfg.typeSearchUrl), {
        type_id: asText(tid),
        page: String(page),
        class: asText(ext.class),
        area: asText(ext.area),
        year: asText(ext.year),
        lang: asText(ext.lang)
      });
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var d = postMultipart(asText(cfg.searchUrl), { keyword: kw, page: String(page), limit: '20' });
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = postMultipart(asText(cfg.detailUrl), { vod_id: asText(vid) });
      var groups = Array.isArray(d.vod_play_list) ? d.vod_play_list : [];
      var froms = [], urls = [];
      for (var i = 0; i < groups.length; i++) {
        var grp = groups[i];
        var pUrls = Array.isArray(grp && grp.parse_urls) ? grp.parse_urls : [];
        var epRows = Array.isArray(grp && grp.urls) ? grp.urls : [];
        var eps = [];
        for (var j = 0; j < epRows.length; j++) {
          var u = asText(epRows[j] && epRows[j].url).trim();
          if (!u) continue;
          eps.push(cleanEpTitle(epRows[j].name || ('第' + (j + 1) + '集')) + '$' + packEp({ u: u, p: pUrls }));
        }
        if (eps.length) {
          froms.push(cleanFromName(grp.title || grp.name || ('线路' + (i + 1))));
          urls.push(eps.join('#'));
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.vod_name),
          vod_pic: sanitizePoster(d.vod_pic, cfg.origin + '/'),
          vod_remarks: asText(d.vod_remarks),
          vod_year: asText(d.vod_year),
          vod_area: asText(d.vod_area),
          vod_actor: asText(d.vod_actor),
          vod_director: asText(d.vod_director),
          vod_content: stripMarkup(d.vod_content || d.vod_blurb),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var ep = unpackEp(id) || { u: asText(id), p: [] };
      var hdrs = { 'User-Agent': asText(cfg.playUa) };
      if (isStreamUrl(ep.u)) return { parse: 0, url: resolveEndpoint(ep.u).url, header: hdrs };
      var parsers = Array.isArray(ep.p) ? ep.p : [];
      for (var i = 0; i < parsers.length; i++) {
        var pu = asText(parsers[i]).trim();
        if (!/^https?:\/\//i.test(pu)) continue;
        var r = fetchSoft(pu + encodeURIComponent(ep.u), { headers: hdrs, timeout: 8000 });
        if (r && r.code >= 200 && r.code < 300) {
          var doc = parseJsonLenient(r.content);
          var mu = isMap(doc) ? asText(doc.url || (isMap(doc.data) && doc.data.url)) : '';
          if (/^https?:\/\//i.test(mu)) return { parse: 0, url: resolveEndpoint(mu).url, header: hdrs };
        }
      }
      if (/^https?:\/\//i.test(ep.u)) return { parse: 0, url: resolveEndpoint(ep.u).url, header: hdrs };
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 9: wexbobo-v1 ----
  ADAPTERS['wexbobo-v1'] = function () {
    var baseHost = asText(cfg.defaultHost).replace(/\/+$/, '');
    var hdrs = { 'User-Agent': asText(cfg.userAgent), Referer: baseHost + '/' };
    function parseList(html, selector) {
      var nodes = pdfa(html, selector);
      var out = [];
      for (var i = 0; i < nodes.length; i++) {
        var node = nodes[i];
        var href = pdfh(node, 'a&&href');
        var title = stripMarkup(pdfh(node, 'a&&title') || pdfh(node, 'img&&alt') || pdfh(node, 'span.sTit&&Text'));
        if (!href || !title) continue;
        out.push({
          vod_id: href,
          vod_name: title,
          vod_pic: sanitizePoster(pdfh(node, 'img&&data-src') || pdfh(node, 'img&&src'), baseHost + '/'),
          vod_remarks: stripMarkup(pdfh(node, 'span.sBottom&&Text'))
        });
      }
      return out;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '综艺' },
          { type_id: '4', type_name: '动漫' },
          { type_id: '26', type_name: '短剧' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      return { list: parseList(fetchStrict(baseHost + '/', { headers: hdrs }).content, 'ul.resize_list > li') };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var cid = asText(ext.cateId || tid);
      var url = baseHost + '/index.php?m=vod-list-id-' + cid + '-pg-' + page + '-order--by-' + asText(ext.by || 'time') + '-class-0-year-' + asText(ext.year) + '-letter--area-' + asText(ext.area) + '-lang-.html';
      var html = fetchStrict(url, { headers: hdrs }).content;
      var list = parseList(html, 'section.mod-bd.clearfix ul > li');
      if (!list.length) list = parseList(html, 'ul.resize_list > li');
      return { page: page, pagecount: list.length >= 15 ? page + 1 : page, limit: 30, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var url = baseHost + '/index.php?m=vod-search-pg-' + page + '-wd-' + encodeURIComponent(kw) + '.html';
      var list = parseList(fetchStrict(url, { headers: hdrs }).content, '.ulPicTxt.clearfix > li');
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var html = fetchStrict(resolveEndpoint(asText(vid), baseHost + '/').url, { headers: hdrs }).content;
      var fromHit = /mac_from\s*=\s*['"]([^'"]*)['"]/i.exec(html);
      var urlHit = /mac_url\s*=\s*(?:unescape\()?['"]([^'"]*)['"]/i.exec(html);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: normalizeTitle(pdfh(html, 'h1--span--small--em&&Text') || pdfh(html, 'h1&&Text') || pdfh(html, 'title&&Text')),
          vod_pic: sanitizePoster(
            pdfh(html, '.pic img&&data-original') ||
            pdfh(html, '.pic img&&data-src') ||
            pdfh(html, '.pic img&&src') ||
            pdfh(html, 'meta[property="og:image"]&&content'),
            baseHost + '/'
          ),
          vod_content: stripMarkup(pdfh(html, '.txtDesc&&Text')),
          vod_play_from: fromHit ? asText(fromHit[1]) : '默认线路',
          vod_play_url: urlHit ? unescape(asText(urlHit[1])) : ''
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id).trim();
      if (isStreamUrl(raw)) return { parse: 0, url: resolveEndpoint(raw, baseHost + '/').url, header: hdrs };
      var parserUrl = '';
      if (raw.indexOf('dJj') === 0) {
        var boot = loadWexBootstrap(true);
        if (boot.mySiteUrl) parserUrl = boot.mySiteUrl.replace(/\/+$/, '') + asText(cfg.boboParsePath) + '?url=' + encodeURIComponent(raw);
      } else if (raw.indexOf('bFWBFI09Z7X3J1pHYeWlwlvocW') === 0) {
        parserUrl = asText(cfg.parseUrlB) + encodeURIComponent(raw);
      } else if (raw.indexOf('aFHBRI09') === 0) {
        parserUrl = asText(cfg.parseUrlA) + encodeURIComponent(raw);
      } else {
        parserUrl = asText(cfg.parseUrlA) + encodeURIComponent(raw);
      }
      if (parserUrl) {
        var r = fetchStrict(parserUrl, { headers: hdrs });
        var doc = parseJsonLenient(r.content);
        var resolved = isMap(doc) ? asText(doc.url || (isMap(doc.data) && doc.data.url)) : '';
        if (!resolved) {
          var m = /(?:url|video\s*:\s*\{\s*url)\s*[=:]\s*['"](https?:\/\/[^'"]+)['"]/i.exec(r.content);
          if (m) resolved = m[1];
        }
        if (/^https?:\/\//i.test(resolved)) return { parse: 0, url: resolveEndpoint(resolved).url, header: hdrs };
      }
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 10: wexikanbot-v1 ----
  ADAPTERS['wexikanbot-v1'] = function () {
    var baseHost = collectCandidateHosts('', [cfg.defaultHost])[0];
    var hdrs = { 'User-Agent': asText(cfg.userAgent), Referer: baseHost + '/' };
    function parseCards(html) {
      var items = pdfa(html, '.v-list a.item, .col-xs-4.col-sm-3.col-md-2.item, a.item');
      var out = [], seen = {};
      for (var i = 0; i < items.length; i++) {
        var it = items[i];
        var href = pdfh(it, 'a&&href') || (/href=["']([^"']+)["']/i.exec(it) || [])[1] || '';
        if (!href || seen[href]) continue;
        var title = stripMarkup(pdfh(it, 'p&&Text') || pdfh(it, 'img&&alt'));
        if (!title) continue;
        seen[href] = true;
        out.push({
          vod_id: href,
          vod_name: title,
          vod_pic: sanitizePoster(pdfh(it, 'img&&data-src') || pdfh(it, 'img&&src'), baseHost + '/'),
          vod_remarks: ''
        });
      }
      return out;
    }

    __drpy.home = function () {
      return {
        class: [{ type_id: 'movie', type_name: '电影' }, { type_id: 'tv', type_name: '剧集' }],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      return { list: parseCards(fetchStrict(baseHost + '/', { headers: hdrs }).content) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var tag = encodeURIComponent(asText(ext.class || '热门'));
      var path = page > 1 ? ('/hot/index-' + asText(tid) + '-' + tag + '-p-' + page + '.html') : ('/hot/index-' + asText(tid) + '-' + tag + '.html');
      var list = parseCards(fetchStrict(baseHost + path, { headers: hdrs }).content);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var path = '/search?q=' + encodeURIComponent(kw) + (page > 1 ? ('&p=' + page) : '');
      var rows = pdfa(fetchStrict(baseHost + path, { headers: hdrs }).content, '.media');
      var list = [];
      for (var i = 0; i < rows.length; i++) {
        var r = rows[i];
        var href = pdfh(r, 'a&&href');
        var name = stripMarkup(pdfh(r, '.title-text&&Text') || pdfh(r, 'h5&&Text'));
        if (!href || !name) continue;
        list.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(r, 'img&&data-src') || pdfh(r, 'img&&src'), baseHost + '/'),
          vod_remarks: stripMarkup(pdfh(r, '.label&&Text'))
        });
      }
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var html = fetchStrict(resolveEndpoint(asText(vid), baseHost + '/').url, { headers: hdrs }).content;
      var cid = pdfh(html, '#current_id&&value');
      var etk = pdfh(html, '#e_token&&value');
      var mtype = pdfh(html, '#mtype&&value') || '2';
      var tail = cid.slice(-4), token = '';
      for (var i = 0; i < tail.length; i++) {
        var offset = (parseInt(tail.charAt(i), 10) || 0) * 3 + 1;
        token += etk.slice(offset, offset + 8);
        etk = etk.slice(offset + 8);
      }
      var res = fetchStrict(baseHost + '/api/getResN?videoId=' + encodeURIComponent(cid) + '&mtype=' + encodeURIComponent(mtype) + '&token=' + encodeURIComponent(token), { headers: hdrs });
      var doc = parseJsonLenient(res.content);
      var rows = isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : [];
      var froms = [], urls = [];
      for (var j = 0; j < rows.length; j++) {
        var parsed = parseJsonLenient(rows[j] && rows[j].resData);
        var arr = Array.isArray(parsed) ? parsed : [];
        for (var k = 0; k < arr.length; k++) {
          var item = arr[k];
          if (isMap(item) && asText(item.flag) && asText(item.url)) {
            froms.push(cleanFromName(item.flag));
            urls.push(asText(item.url).replace(/##/g, '#'));
          }
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: stripMarkup(pdfh(html, 'h2.title&&Text') || pdfh(html, 'title&&Text')),
          vod_pic: sanitizePoster(pdfh(html, '.item-root img&&data-src') || pdfh(html, '.item-root img&&src'), baseHost + '/'),
          vod_year: stripMarkup(pdfh(html, '.year&&Text')),
          vod_area: stripMarkup(pdfh(html, '.country&&Text')),
          vod_actor: stripMarkup(pdfh(html, '.celebrity&&Text')),
          vod_content: stripMarkup(pdfh(html, '.summary&&Text')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id), baseHost + '/').url, header: hdrs };
    };
  };

  // ---- Adapter 11: wexyiys-v1 ----
  ADAPTERS['wexyiys-v1'] = function () {
    function decryptSpkiPublic(pemText, cipherB64) {
      function b64ToBytes(raw) {
        var clean = asText(raw).replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
        var wa = CryptoJS.enc.Base64.parse(clean);
        var buf = new Uint8Array(wa.sigBytes);
        for (var i = 0; i < wa.sigBytes; i++) {
          buf[i] = (wa.words[i >>> 2] >>> (24 - (i % 4) * 8)) & 255;
        }
        return buf;
      }
      function parseAsn1(buf, offset) {
        var tag = buf[offset++];
        var len = buf[offset++];
        if (len & 0x80) {
          var count = len & 0x7f;
          len = 0;
          for (var i = 0; i < count; i++) len = (len << 8) | buf[offset++];
        }
        return { tag: tag, start: offset, len: len, end: offset + len };
      }
      function bytesToBigInt(bytes) {
        var acc = 0n;
        for (var i = 0; i < bytes.length; i++) acc = (acc << 8n) | BigInt(bytes[i]);
        return acc;
      }
      function powMod(base, exp, mod) {
        var acc = 1n, cur = base % mod, e = exp;
        while (e > 0n) {
          if (e & 1n) acc = (acc * cur) % mod;
          e >>= 1n;
          cur = (cur * cur) % mod;
        }
        return acc;
      }
      var der = b64ToBytes(pemText);
      var seq = parseAsn1(der, 0);
      var alg = parseAsn1(der, seq.start);
      var bits = parseAsn1(der, alg.end);
      var keySeq = parseAsn1(der, bits.start + 1);
      var modNode = parseAsn1(der, keySeq.start);
      var expNode = parseAsn1(der, modNode.end);
      var modN = bytesToBigInt(der.subarray(modNode.start, modNode.end));
      var expE = bytesToBigInt(der.subarray(expNode.start, expNode.end));
      var plainBig = powMod(bytesToBigInt(b64ToBytes(cipherB64)), expE, modN);
      var keyBytes = modNode.len - (der[modNode.start] === 0 ? 1 : 0);
      var block = new Uint8Array(keyBytes);
      for (var idx = keyBytes - 1; idx >= 0; idx--) {
        block[idx] = Number(plainBig & 255n);
        plainBig >>= 8n;
      }
      if (block[0] !== 0 || (block[1] !== 1 && block[1] !== 2)) abort('drpy_crypto_invalid');
      var zeroIdx = -1;
      for (var s = 2; s < block.length; s++) {
        if (block[s] === 0) { zeroIdx = s; break; }
      }
      if (zeroIdx < 0) abort('drpy_crypto_invalid');
      var payload = block.subarray(zeroIdx + 1);
      var words = [];
      for (var p = 0; p < payload.length; p++) {
        words[p >>> 2] = (words[p >>> 2] || 0) | (payload[p] << (24 - (p % 4) * 8));
      }
      var wa = CryptoJS.lib.WordArray.create(words, payload.length);
      return CryptoJS.enc.Utf8.stringify(wa);
    }
    var session = null;
    function ensureSession() {
      if (session) return session;
      var appId = randFromCharset(16, '0123456789abcdefghijklmnopqrstuvwxyz');
      var boundary = '----KinoYiForm' + randHex(12);
      var ts = String(Math.floor(Date.now() / 1000));
      var body = [
        '--' + boundary, 'Content-Disposition: form-data; name="appID"', '', appId,
        '--' + boundary, 'Content-Disposition: form-data; name="timestamp"', '', ts,
        '--' + boundary + '--', ''
      ].join('\r\n');
      var r = fetchStrict(asText(cfg.genKeyUrl), {
        method: 'POST',
        headers: {
          'User-Agent': asText(cfg.apiUa),
          'APP-ID': appId,
          'X-Auth-Flow': '1',
          'Content-Type': 'multipart/form-data; boundary=' + boundary
        },
        body: body
      });
      var doc = parseJsonLenient(r.content);
      var enc = isMap(doc) ? asText(doc.data) : '';
      if (!enc) abort('drpy_authentication_required');
      var token = decryptSpkiPublic(asText(cfg.rsaPublicKeyPem), enc).trim();
      session = { appId: appId, tokenSuffix: '&token=' + token };
      return session;
    }
    function signedGet(baseUrl, entries) {
      var sess = ensureSession();
      var rawQs = entries.map(function (kv) { return kv[0] + '=' + kv[1]; }).join('&');
      var encQs = entries.map(function (kv) { return encodeURIComponent(kv[0]) + '=' + encodeURIComponent(kv[1]); }).join('&');
      var digest = sha256Digest(rawQs + sess.tokenSuffix);
      var full = baseUrl.indexOf('?timestamp=') >= 0
        ? (baseUrl.split('?')[0] + '?' + encQs)
        : (baseUrl + (baseUrl.indexOf('?') >= 0 ? '&' : '?') + encQs);
      var r = fetchStrict(full, {
        headers: { 'User-Agent': asText(cfg.apiUa), 'APP-ID': sess.appId, 'X-Auth-Flow': '1', 'X-HASH-Data': digest }
      });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return doc.data !== undefined ? doc.data : doc;
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var id = asText(it.vodId || it.vod_id || it.id).trim();
      var name = asText(it.vodName || it.vod_name || it.name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vodPic || it.vod_pic || it.pic, cfg.origin + '/'),
        vod_remarks: asText(it.vodRemarks || it.vod_remarks || it.remarks).trim()
      };
    }

    __drpy.home = function () {
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.typeListUrl), [['timestamp', ts]]);
      var arr = Array.isArray(d) ? d : (isMap(d) && Array.isArray(d.list) ? d.list : []);
      var classes = [];
      for (var i = 0; i < arr.length; i++) {
        var tid = asText(arr[i] && (arr[i].typeId || arr[i].type_id)).trim();
        var tname = asText(arr[i] && (arr[i].typeName || arr[i].type_name)).trim();
        if (tid && tname) classes.push({ type_id: tid, type_name: tname });
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.vodListUrl), [
        ['area', ''], ['by', 'time'], ['class', ''], ['lang', ''],
        ['limit', '30'], ['page', '1'], ['tid', '1'], ['timestamp', ts], ['year', '']
      ]);
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      return { list: arr.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.vodListUrl), [
        ['area', asText(ext.area)], ['by', asText(ext.by || 'time')], ['class', asText(ext.class)], ['lang', asText(ext.lang)],
        ['limit', '45'], ['page', String(page)], ['tid', asText(tid)], ['timestamp', ts], ['year', asText(ext.year)]
      ]);
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 45, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.searchUrlApi), [['key', kw], ['limit', '20'], ['page', String(page)], ['timestamp', ts]]);
      var arr = isMap(d) && Array.isArray(d.list) ? d.list : (Array.isArray(d) ? d : []);
      var list = arr.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.vodInfoUrl), [['tid', ''], ['timestamp', ts], ['vodId', asText(vid)]]);
      var groups = Array.isArray(d.vodPlayList || d.playList) ? (d.vodPlayList || d.playList) : [];
      var froms = [], urls = [];
      for (var i = 0; i < groups.length; i++) {
        var pl = groups[i];
        var sc = asText(pl && (pl.sourceCode || pl.playerCode || pl.from));
        var rows = Array.isArray(pl && (pl.urls || pl.episodeList)) ? (pl.urls || pl.episodeList) : [];
        var eps = [];
        for (var j = 0; j < rows.length; j++) {
          var u = asText(rows[j] && (rows[j].urlEncode || rows[j].url)).trim();
          if (!u) continue;
          eps.push(cleanEpTitle(rows[j].name || ('第' + (j + 1) + '集')) + '$' + packEp({ s: sc, u: u }));
        }
        if (eps.length) {
          froms.push(cleanFromName(pl.sourceName || pl.name || sc || ('线路' + (i + 1))));
          urls.push(eps.join('#'));
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.vodName || d.vod_name),
          vod_pic: sanitizePoster(d.vodPic || d.vod_pic, cfg.origin + '/'),
          vod_remarks: asText(d.vodRemarks || d.vod_remarks),
          vod_year: asText(d.vodYear || d.vod_year),
          vod_area: asText(d.vodArea || d.vod_area),
          vod_actor: asText(d.vodActor || d.vod_actor),
          vod_director: asText(d.vodDirector || d.vod_director),
          vod_content: stripMarkup(d.vodContent || d.vod_content),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var ep = unpackEp(id) || { s: asText(flag), u: asText(id) };
      if (isStreamUrl(ep.u)) return { parse: 0, url: resolveEndpoint(ep.u).url, header: { 'User-Agent': asText(cfg.playUa) } };
      var ts = String(Math.floor(Date.now() / 1000));
      var d = signedGet(asText(cfg.playUrlApi), [['sourceCode', asText(ep.s)], ['timestamp', ts], ['urlEncode', asText(ep.u)]]);
      var mu = isMap(d) ? asText(d.url || d.playUrl) : asText(d);
      if (!mu) abort('drpy_media_unresolved');
      return { parse: 0, url: resolveEndpoint(mu).url, header: { 'User-Agent': asText(cfg.playUa) } };
    };
  };

  // ---- Adapter 12: wexhanxiaoquan-v1 ----
  ADAPTERS['wexhanxiaoquan-v1'] = function () {
    var baseHost = collectCandidateHosts('', [cfg.defaultHost])[0];
    var dev = local.get('wexhanxiaoquan-v1', 'device');
    if (!isMap(dev) || !asText(dev.uid)) {
      dev = {
        uid: randFromCharset(20, '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'),
        said: randHex(16),
        oa: randHex(16),
        it: Date.now() - 1209600000,
        uuid: randFromCharset(32, '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ')
      };
      local.set('wexhanxiaoquan-v1', 'device', dev);
    }
    var rewardCache = {};
    function buildHeaders() {
      var now = Date.now();
      var uidMd5 = md5Digest(dev.uid);
      var meta = JSON.stringify({
        emu: 0, ou: 0, it: dev.it, iit: dev.it, bs: 0, uid: dev.uid,
        pc: 0, tm: 81, d8m: '0,0,0,0,0,0,0,4', md: 'V2238A', maker: 'vivo', osv: '12',
        br: 95, rpc: 0, scc: 2, plc: 6, toc: 19, tsc: 10, ts: now, pa: 1, crec: 0,
        nw: 2, px: '0', isp: '', ai: dev.said, oa: dev.oa, dpc: 0, dsc: 0,
        qpc: 0, apad: 0, pk: asText(cfg.appPkg)
      });
      return {
        app: 'hj',
        ch: 'vivo',
        said: dev.said,
        uk: aesCbcEnc(dev.uid, asText(cfg.signSaltA), asText(cfg.signSaltB)),
        vn: asText(cfg.appVer),
        sign: aesCbcEnc(meta, uidMd5.slice(0, 16), uidMd5.slice(16, 32)),
        'User-Agent': asText(cfg.apiUa),
        vc: asText(cfg.appVc)
      };
    }
    function decryptFlexible(cipherB64, keyStr, ivStr) {
      var modes = [CryptoJS.pad.Pkcs7, CryptoJS.pad.ZeroPadding, CryptoJS.pad.NoPadding];
      for (var i = 0; i < modes.length; i++) {
        try {
          var txt = CryptoJS.AES.decrypt(asText(cipherB64), CryptoJS.enc.Utf8.parse(asText(keyStr)), {
            iv: CryptoJS.enc.Utf8.parse(asText(ivStr)),
            mode: CryptoJS.mode.CBC,
            padding: modes[i]
          }).toString(CryptoJS.enc.Utf8);
          var trimmed = asText(txt).replace(/[\x00-\x08\x0b\x0c\x0e-\x1f]+$/g, '').trim();
          if (trimmed) return trimmed;
        } catch (_) {}
      }
      return '';
    }
    function unwrapData(doc) {
      if (!isMap(doc)) return null;
      if (typeof doc.data === 'string' && doc.data.length > 20) {
        var h = md5Digest(md5Digest(dev.uid + asText(doc.ts)) + asText(cfg.aesIvDefault));
        var plain = decryptFlexible(doc.data, h.slice(0, 16), h.slice(16, 32));
        var parsed = parseJsonLenient(plain);
        if (parsed) return parsed;
        var s = plain.indexOf('{'), e = plain.lastIndexOf('}');
        if (s >= 0 && e > s) {
          parsed = parseJsonLenient(plain.slice(s, e + 1));
          if (parsed) return parsed;
        }
        return null;
      }
      return isMap(doc.data) ? doc.data : doc;
    }
    function apiGet(path, params) {
      var p = isMap(params) ? params : {};
      var qs = Object.keys(p).filter(function (k) { return asText(p[k]) !== ''; }).map(function (k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(asText(p[k]));
      }).join('&');
      var url = baseHost + path + (qs ? ((path.indexOf('?') >= 0 ? '&' : '?') + qs) : '');
      var r = fetchStrict(url, { headers: buildHeaders() });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc) || Number(doc.rescode) !== 0) abort('drpy_source_response');
      return unwrapData(doc) || {};
    }
    function rewriteCdn(rawUrl) {
      var u = asText(rawUrl).trim();
      if (!u || !/^http:\/\//i.test(u)) return u;
      if (u.indexOf('voldn') < 0 && u.indexOf('hwcpicc') < 0) return u;
      var slash = u.indexOf('/', u.indexOf('://') + 3);
      return slash > 0 ? (asText(cfg.picCdnHost).replace(/\/+$/, '') + u.slice(slash)) : u;
    }
    function resolvePic(it) {
      if (!isMap(it)) return '';
      if (isMap(it.image)) return sanitizePoster(it.image.url || it.image.thumb, baseHost + '/');
      if (typeof it.image === 'string' && it.image) return sanitizePoster(it.image, baseHost + '/');
      return sanitizePoster(it.poster || it.thumb, baseHost + '/');
    }
    function mapCard(it) {
      if (!isMap(it)) return null;
      var sid = asText(it.sid).trim();
      var name = asText(it.name).trim();
      if (!sid || !name) return null;
      return {
        vod_id: sid,
        vod_name: name,
        vod_pic: resolvePic(it),
        vod_remarks: asText(it.conerMemo || it.detailMemo || it.shorthand).trim()
      };
    }
    function walkCards(node, out, seen) {
      if (!node) return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) walkCards(node[i], out, seen);
        return;
      }
      if (!isMap(node)) return;
      var c = mapCard(node);
      if (c) {
        if (!seen[c.vod_id]) { seen[c.vod_id] = 1; out.push(c); }
        return;
      }
      var keys = Object.keys(node);
      for (var k = 0; k < keys.length; k++) {
        if (keys[k] === 'groups' || keys[k] === 'filters' || keys[k] === 'cates') continue;
        walkCards(node[keys[k]], out, seen);
      }
    }

    __drpy.home = function () {
      var d = apiGet('/api/series2/arrange/cate', { stype: '1', page: '1' });
      var groups = Array.isArray(d.groups) ? d.groups : [];
      var classes = [];
      for (var i = 0; i < groups.length; i++) {
        var st = asText(groups[i] && groups[i].stype).trim();
        var nm = asText(groups[i] && groups[i].name).trim();
        if (st && nm) classes.push({ type_id: st, type_name: nm });
      }
      if (!classes.length) {
        classes = [{ type_id: '1', type_name: '韩剧' }, { type_id: '2', type_name: '综艺' }, { type_id: '3', type_name: '电影' }];
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      var list = [], seen = {};
      try { walkCards(apiGet('/api/index/recommend_v5', { page: '1' }), list, seen); } catch (_) {}
      if (!list.length) walkCards(apiGet('/api/series2/arrange/cate', { stype: '1', page: '1' }), list, seen);
      return { list: list };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = isMap(extend) ? extend : {};
      var params = { stype: asText(tid), page: String(page) };
      if (asText(ext.cid) && asText(ext.cid) !== '-1') params.cid = asText(ext.cid);
      if (asText(ext.sort)) params.sort = asText(ext.sort);
      if (asText(ext.year)) params.year = asText(ext.year);
      var d = apiGet('/api/series2/arrange/cate', params);
      var list = [];
      walkCards(d, list, {});
      var hasMore = Number(d.more) > 0 || list.length >= 20;
      return { page: page, pagecount: hasMore ? page + 1 : page, limit: 30, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var d = apiGet('/api/search/s4', { k: kw, srefer: 'search', type: '0', page: String(page) });
      var list = [];
      walkCards(d, list, {});
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var d = apiGet('/api/series2/detail/normal', { sid: asText(vid) });
      var s = isMap(d.series) ? d.series : d;
      var items = Array.isArray(d.playItems) ? d.playItems : [];
      var tiers = [['蓝光1080P', '11', '1'], ['高清720P', '10', '1'], ['标清480P', '2', '0']];
      var froms = [], urls = [];
      for (var t = 0; t < tiers.length; t++) {
        var tier = tiers[t];
        var eps = [];
        for (var i = 0; i < items.length; i++) {
          var item = items[i];
          var pid = asText(item && item.pid).trim();
          if (!pid) continue;
          eps.push(cleanEpTitle(item.title || ('第' + (item.serialNo || (i + 1)) + '集')) + '$' + [asText(vid), pid, '', tier[1], tier[2]].join('|||'));
        }
        if (eps.length) { froms.push(tier[0]); urls.push(eps.join('#')); }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(s.name),
          vod_pic: resolvePic(s),
          vod_year: asText(s.year),
          vod_area: '韩国',
          vod_actor: asText(s.crew),
          vod_content: stripMarkup(s.intro || s.shorthand),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var sp = asText(id).split('|||');
      var pid = asText(sp[1]).trim();
      var scid = asText(sp[2]).trim();
      var sq = asText(sp[3] || '10').trim();
      var re = asText(sp[4] || '0').trim();
      if (!pid) abort('drpy_media_unresolved');
      if (!scid) {
        var epDetail = apiGet('/api/series2/episode/detail', { pid: pid });
        var srcs = isMap(epDetail.playItem) && Array.isArray(epDetail.playItem.sources) ? epDetail.playItem.sources : [];
        scid = srcs.length && isMap(srcs[0]) ? asText(srcs[0].scid).trim() : '';
      }
      if (!scid) abort('drpy_media_unresolved');
      var ttk = rewardCache[pid] && rewardCache[pid].exp > Date.now() ? rewardCache[pid].tok : '';
      if (!ttk) {
        var rw = apiGet('/api/carp/reward/v2', { scene: 'ad_series_play' });
        var traceId = asText(rw.traceId);
        if (traceId) {
          var uidMd5 = md5Digest(dev.uid);
          var postBody = JSON.stringify({
            data: aesCbcEnc(JSON.stringify({ pid: pid, scene: 'ad_series_play', traceId: traceId }), uidMd5.slice(0, 16), uidMd5.slice(16, 32))
          });
          var hdrs = Object.assign(buildHeaders(), {
            'Content-Type': 'application/json',
            aps: md5Digest(postBody + asText(cfg.rewardAps))
          });
          var rpRes = fetchStrict(baseHost + '/api/carp/reward/rp/v2', { method: 'POST', headers: hdrs, body: postBody });
          var rpDoc = parseJsonLenient(rpRes.content);
          var rpDec = isMap(rpDoc) && Number(rpDoc.rescode) === 0 ? unwrapData(rpDoc) : null;
          if (isMap(rpDec) && isMap(rpDec.rewardTokenInfo)) {
            ttk = asText(rpDec.rewardTokenInfo.token);
            if (ttk) rewardCache[pid] = { tok: ttk, exp: Date.now() + 3600 * 1000 };
          }
        }
      }
      if (!ttk) abort('drpy_authentication_required');
      var sec = String(Math.floor(Date.now() / 1000));
      var rslvSign = md5Digest('&version=' + asText(cfg.appVer) + '&uuid=' + dev.uuid + '&udid=' + md5Digest(dev.uid) + '&ttk=' + ttk + '&t=' + sec + '&sq=' + sq + '&scid=' + scid + '&re=' + re + '&pid=' + pid + asText(cfg.rslvTail));
      var rslv = apiGet('/api/series/rslvV4', {
        version: asText(cfg.appVer), uuid: dev.uuid, t: sec, sq: sq, scid: scid, re: re, pid: pid, dt: 'android', ttk: ttk, sign: rslvSign
      });
      var datas = Array.isArray(rslv.datas) ? rslv.datas : [];
      var fmt = Number(rslv.format) || 2;
      var segs = [], durs = [];
      for (var i = 0; i < datas.length; i++) {
        var row = datas[i];
        if (!isMap(row)) continue;
        var raw = asText(row.data || row.playUrl || row.url).trim();
        var decUrl = '';
        if (/^https?:\/\//i.test(raw)) {
          decUrl = raw;
        } else if (raw) {
          var ivs = [asText(cfg.decodeKeyA), asText(cfg.decodeKeyB)];
          for (var c = 0; c < ivs.length && !decUrl; c++) {
            try {
              var txt = decryptFlexible(raw, asText(cfg.decodeKeyC), ivs[c]);
              var j = txt.indexOf('{') === 0 ? parseJsonLenient(txt) : null;
              var cand = isMap(j) ? asText(j.playUrl || j.url) : txt.trim();
              if (/^https?:\/\//i.test(cand)) decUrl = cand;
            } catch (_) {}
          }
        }
        if (decUrl) {
          segs.push(rewriteCdn(decUrl));
          durs.push(String(Number(row.duration || row.dur) || 0));
        }
      }
      if (!segs.length) abort('drpy_media_unresolved');
      if (segs.length === 1) {
        if (/\.m3u8(?:[?#]|$)/i.test(segs[0])) {
          return { parse: 0, url: getProxy() + '&url=' + encodeURIComponent(segs[0]) };
        }
        return { parse: 0, url: resolveEndpoint(segs[0]).url, header: { 'User-Agent': 'tdc.8260' } };
      }
      return {
        parse: 0,
        url: getProxy() + '&fmt=' + fmt + '&dur=' + encodeURIComponent(durs.join(',')) + '&url=' + encodeURIComponent(encodeB64(segs.join('|||')))
      };
    };
    __drpy.proxy = function (params) {
      var rawU = asText(params && params.url).trim();
      if (!rawU) return [400, 'text/plain; charset=utf-8', 'Missing url'];
      var fmt = asText(params && params.fmt).trim();
      if (!fmt && /^https?:\/\//i.test(rawU)) {
        var idx = rawU.indexOf('.m3u8');
        var suffix = idx > 0 ? rawU.slice(idx + 5) : '';
        var r = fetchStrict(rawU, { headers: { 'User-Agent': asText(cfg.playUa) } });
        var body = asText(r.content).replace(/\/m3u8\//g, asText(cfg.m3u8CdnBase));
        if (suffix) body = body.split('.ts' + suffix).join('.ts');
        return [200, 'application/vnd.apple.mpegurl', body];
      }
      var decoded = '';
      try { decoded = decodeB64(rawU); } catch (_) { decoded = rawU; }
      var segUrls = decoded.split('|||').map(rewriteCdn).filter(function (x) { return /^https?:\/\//i.test(x); });
      if (!segUrls.length) return [502, 'text/plain; charset=utf-8', 'Empty segments'];
      var durArr = asText(params && params.dur).split(',');
      if (Number(fmt) === 1) {
        var lines = ['#EXTM3U', '#EXT-X-VERSION:3', '#EXT-X-MEDIA-SEQUENCE:0'];
        var maxDur = 10;
        for (var i = 0; i < segUrls.length; i++) {
          var rawDur = Number(durArr[i]) || 600;
          var secDur = rawDur > 10000 ? Math.max(1, Math.floor(rawDur / 1000)) : Math.max(1, rawDur);
          if (secDur > maxDur) maxDur = secDur;
          if (i > 0) lines.push('#EXT-X-DISCONTINUITY');
          lines.push('#EXTINF:' + secDur + '.000,');
          lines.push(segUrls[i]);
        }
        lines.splice(2, 0, '#EXT-X-TARGETDURATION:' + maxDur);
        lines.push('#EXT-X-ENDLIST');
        return [200, 'application/vnd.apple.mpegurl', lines.join('\n')];
      }
      var merged = ['#EXTM3U', '#EXT-X-VERSION:3'];
      var targetDur = 10, added = 0;
      for (var s = 0; s < segUrls.length; s++) {
        var sr = fetchSoft(segUrls[s], { headers: { 'User-Agent': 'tdc.8260' }, timeout: 8000 });
        if (!sr || !asText(sr.content)) continue;
        if (added > 0) merged.push('#EXT-X-DISCONTINUITY');
        var sLines = asText(sr.content).split(/\r?\n/);
        for (var l = 0; l < sLines.length; l++) {
          var ln = sLines[l].trim();
          if (!ln || ln.indexOf('#EXTM3U') === 0 || ln.indexOf('#EXT-X-VERSION') === 0 || ln.indexOf('#EXT-X-MEDIA-SEQUENCE') === 0 || ln.indexOf('#EXT-X-ENDLIST') === 0) continue;
          if (ln.indexOf('#EXT-X-TARGETDURATION:') === 0) {
            var td = parseInt(ln.slice(22), 10) || 10;
            if (td > targetDur) targetDur = td;
            continue;
          }
          if (ln.charAt(0) !== '#') ln = joinUrl(segUrls[s], ln);
          merged.push(ln);
          added++;
        }
      }
      if (!added) return [502, 'text/plain; charset=utf-8', 'All segments failed'];
      merged.splice(2, 0, '#EXT-X-TARGETDURATION:' + targetDur, '#EXT-X-MEDIA-SEQUENCE:0');
      merged.push('#EXT-X-ENDLIST');
      return [200, 'application/vnd.apple.mpegurl', merged.join('\n')];
    };
  };

  // ---- Adapter 13: wexmodu-v1 ----
  ADAPTERS['wexmodu-v1'] = function () {
    var hdrs = { 'User-Agent': asText(cfg.userAgent || 'Mozilla/5.0') };
    function mapRows(arr) {
      if (!Array.isArray(arr)) return [];
      return arr.map(function (it) {
        if (!isMap(it) || !it.vod_id) return null;
        return {
          vod_id: String(it.vod_id),
          vod_name: asText(it.vod_name),
          vod_pic: sanitizePoster(it.vod_pic),
          vod_remarks: asText(it.vod_remarks)
        };
      }).filter(Boolean);
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '4', type_name: '港台动漫' },
          { type_id: '5', type_name: '动漫电影' },
          { type_id: '1', type_name: '国产动漫' },
          { type_id: '2', type_name: '日韩动漫' },
          { type_id: '3', type_name: '欧美动漫' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var doc = parseJsonLenient(fetchStrict(cfg.apiBase + '?ac=detail&t=1&pg=1', { headers: hdrs }).content);
      return { list: mapRows(doc && doc.list) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var cid = asText((extend && extend.cateId) || tid || '1');
      var doc = parseJsonLenient(fetchStrict(cfg.apiBase + '?ac=detail&t=' + encodeURIComponent(cid) + '&pg=' + page, { headers: hdrs }).content);
      var list = mapRows(doc && doc.list);
      return {
        page: Number(doc && doc.page) || page,
        pagecount: Number(doc && doc.pagecount) || (list.length ? page + 1 : page),
        limit: Number(doc && doc.limit) || 20,
        total: Number(doc && doc.total) || list.length,
        list: list
      };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var doc = parseJsonLenient(fetchStrict(cfg.searchApiPrefix + page + '&wd=' + encodeURIComponent(kw), { headers: hdrs }).content);
      var list = mapRows(doc && doc.list);
      return {
        page: page,
        pagecount: Number(doc && doc.pagecount) || 1,
        limit: Number(doc && doc.limit) || 20,
        total: Number(doc && doc.total) || list.length,
        list: list
      };
    };
    __drpy.detail = function (vid) {
      var doc = parseJsonLenient(fetchStrict(cfg.detailApiPrefix + encodeURIComponent(asText(vid)), { headers: hdrs }).content);
      var item = doc && Array.isArray(doc.list) && doc.list[0];
      if (!isMap(item)) abort('drpy_source_unavailable');
      return {
        list: [{
          vod_id: String(item.vod_id || vid),
          vod_name: asText(item.vod_name),
          vod_pic: sanitizePoster(item.vod_pic),
          vod_year: asText(item.vod_year),
          vod_content: stripMarkup(item.vod_content),
          vod_director: asText(item.vod_director),
          vod_actor: asText(item.vod_actor),
          vod_play_from: asText(item.vod_play_from || '播放'),
          vod_play_url: asText(item.vod_play_url)
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id)).url, header: hdrs };
    };
  };

  // ---- Adapter 14: wexhaokan-v1 ----
  ADAPTERS['wexhaokan-v1'] = function () {
    var hdrs = {
      'Content-Type': 'application/x-www-form-urlencoded; charset=utf-8',
      'User-Agent': asText(cfg.userAgent),
      'Cookie': asText(cfg.cookie),
      'Talos-Module-Version': asText(cfg.modVersion),
      'Talos-Module-Name': asText(cfg.modName)
    };
    var defaultTag = '';
    function postForm(url, formBody) {
      var r = fetchStrict(url, { method: 'POST', data: formBody, headers: hdrs, timeout: 9000 });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return doc;
    }

    __drpy.home = function () {
      var doc = postForm(cfg.originUrl, 'from=feed');
      var dataObj = isMap(doc.data) ? doc.data : {};
      var classes = [], seen = {};
      function addTag(t) {
        if (!isMap(t) || !asText(t.tag_id) || !asText(t.name) || seen[asText(t.tag_id)]) return;
        seen[asText(t.tag_id)] = true;
        classes.push({ type_id: asText(t.tag_id), type_name: asText(t.name) });
      }
      if (Array.isArray(dataObj.playlet_tags)) {
        for (var i = 0; i < dataObj.playlet_tags.length; i++) addTag(dataObj.playlet_tags[i]);
      }
      if (Array.isArray(dataObj.playlet_shelf_filter_panel)) {
        for (var p = 0; p < dataObj.playlet_shelf_filter_panel.length; p++) {
          var grp = dataObj.playlet_shelf_filter_panel[p];
          if (isMap(grp) && Array.isArray(grp.tag_list)) {
            for (var j = 0; j < grp.tag_list.length; j++) addTag(grp.tag_list[j]);
          }
        }
      } else if (isMap(dataObj.playlet_shelf_filter_panel) && Array.isArray(dataObj.playlet_shelf_filter_panel.tag_list)) {
        for (var k = 0; k < dataObj.playlet_shelf_filter_panel.tag_list.length; k++) {
          addTag(dataObj.playlet_shelf_filter_panel.tag_list[k]);
        }
      }
      defaultTag = classes.length ? classes[0].type_id : '1';
      return { class: classes, filters: {} };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var tagId = asText(tid || defaultTag || '1');
      var doc = postForm(cfg.tagsFeedUrl, 'rn=9&tag_id=' + encodeURIComponent(tagId) + '&pn=' + page);
      var rows = isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : [];
      var list = rows.map(function (it) {
        if (!isMap(it) || !asText(it.playlet_id)) return null;
        return {
          vod_id: asText(it.playlet_id) + '|||' + asText(it.progress_vid),
          vod_name: asText(it.playlet_title),
          vod_pic: sanitizePoster(it.playlet_poster),
          vod_remarks: asText(it.episodes_num_text)
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 9 ? page + 1 : page, limit: 9, total: 999, list: list };
    };
    __drpy.homeVod = function () {
      if (!defaultTag) { try { __drpy.home(); } catch (_) {} }
      return { list: __drpy.category(defaultTag || '1', 1).list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var doc = postForm(cfg.searchUrl, 'search_word=' + encodeURIComponent(kw));
      var rows = Array.isArray(doc.data) ? doc.data : (isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : []);
      var list = rows.map(function (it) {
        if (!isMap(it) || !asText(it.id)) return null;
        return {
          vod_id: asText(it.id) + '|||',
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.cover_url),
          vod_remarks: asText(it.tag)
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var parts = asText(vid).split('|||');
      var pid = asText(parts[0]).trim();
      var evid = asText(parts[1] || '').trim();
      if (!pid) abort('drpy_source_unavailable');
      if (!evid) {
        try {
          var formData = asText(cfg.detailFormPart1) + String(Date.now()) + asText(cfg.detailFormPart2) + encodeURIComponent(pid) + asText(cfg.detailFormPart3);
          var clDoc = postForm(cfg.detailApiUrl, encodeURIComponent('video/commonlist') + '=' + encodeURIComponent(formData));
          var clData = isMap(clDoc['video/commonlist']) ? clDoc['video/commonlist'].data : clDoc.data;
          var results = isMap(clData) && Array.isArray(clData.results) ? clData.results : [];
          if (results.length && isMap(results[0]) && isMap(results[0].content) && asText(results[0].content.vid)) {
            evid = asText(results[0].content.vid).trim();
          }
        } catch (_) {}
      }
      var recBody = 'playlet_id=' + encodeURIComponent(pid) + (evid ? ('&vid=' + encodeURIComponent(evid)) : '');
      var recDoc = postForm(cfg.recDetailUrl, recBody);
      var rd = isMap(recDoc.data) ? recDoc.data : {};
      var eps = [];
      var vidList = Array.isArray(rd.vid_list) ? rd.vid_list : [];
      if (vidList.length) {
        for (var i = 0; i < vidList.length; i++) {
          var item = vidList[i];
          var itemVid = isMap(item) ? asText(item.vid || item.id) : asText(item);
          if (itemVid) eps.push('第' + (i + 1) + '集$' + itemVid + '|||' + pid);
        }
      } else if (evid) {
        eps.push('第1集$' + evid + '|||' + pid);
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(rd.playlet_title),
          vod_pic: sanitizePoster(rd.playlet_poster),
          vod_content: stripMarkup(rd.description),
          vod_play_from: eps.length ? '播放' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var parts = asText(id).split('|||');
      var evid = asText(parts[0]).trim();
      var pid = asText(parts[1] || '').trim();
      if (!evid) abort('drpy_media_unresolved');
      var qData = 'method=post&vid=' + encodeURIComponent(evid) + asText(cfg.playPart1) + encodeURIComponent(pid) + asText(cfg.playPart2);
      var doc = postForm(cfg.playApiUrl, encodeURIComponent('video/relate') + '=' + encodeURIComponent(qData));
      var rel = isMap(doc['video/relate']) ? doc['video/relate'] : doc;
      var clarity = isMap(rel.data) && isMap(rel.data.cur_video) && Array.isArray(rel.data.cur_video.clarityUrl)
        ? rel.data.cur_video.clarityUrl : [];
      var chosen = '';
      var order = ['1080p', 'sc'];
      for (var p = 0; p < order.length && !chosen; p++) {
        for (var i = 0; i < clarity.length; i++) {
          if (isMap(clarity[i]) && asText(clarity[i].key) === order[p] && asText(clarity[i].url)) {
            chosen = asText(clarity[i].url);
            break;
          }
        }
      }
      if (!chosen) {
        for (var j = 0; j < clarity.length; j++) {
          if (isMap(clarity[j]) && asText(clarity[j].url)) { chosen = asText(clarity[j].url); break; }
        }
      }
      if (!chosen) abort('drpy_media_unresolved');
      return { parse: 0, url: resolveEndpoint(chosen).url, header: { 'User-Agent': asText(cfg.userAgent) } };
    };
  };

  // ---- Adapter 15: wexqimiao-v1 ----
  ADAPTERS['wexqimiao-v1'] = function () {
    var hostBc = '', hostKs = '';
    var salt = asText(cfg.signSalt || '');
    function encodeDeviceBlob(jsonStr) {
      var b64 = encodeB64(jsonStr);
      var digits = 'MUlErYWbdJ';
      var upper = asText(cfg.qmParams1);
      var lower = asText(cfg.qmParams2);
      var out = '';
      for (var i = 0; i < b64.length; i++) {
        var c = b64.charCodeAt(i);
        if (c === 0x2b) out += 'P';
        else if (c === 0x2f) out += 'X';
        else if (c >= 0x30 && c <= 0x39) out += digits.charAt(c - 0x30);
        else if (c >= 0x41 && c <= 0x5a) out += upper.charAt(c - 0x41);
        else if (c >= 0x61 && c <= 0x7a) out += lower.charAt(c - 0x61);
        else out += b64.charAt(i);
      }
      return out;
    }
    function buildHeaders() {
      var dev = {
        'static_score': '0.8',
        'uuid': asText(cfg.uuid),
        'device-id': asText(cfg.deviceId),
        'mac': '',
        'sourceuid': asText(cfg.sourceUid),
        'refresh-type': '0',
        'model': 'M2012K10C',
        'wlb-imei': '',
        'client-id': asText(cfg.trackId),
        'brand': 'Redmi',
        'oaid': '',
        'oaid-no-cache': '',
        'sys-ver': '11',
        'trusted-id': '',
        'phone-level': 'H',
        'imei': '',
        'wlb-uid': '',
        'session-id': String(Date.now())
      };
      var qp = encodeDeviceBlob(JSON.stringify(dev));
      return {
        'authorization': '',
        'reg': '',
        'is-white': '',
        'user-agent': 'webviewversion/0',
        'net-env': '1',
        'channel': asText(cfg.channel),
        'platform': 'android',
        'application-id': asText(cfg.appId),
        'app-version': '10001',
        'qm-params': qp,
        'no-permiss': '3',
        'sign': md5Digest(asText(cfg.authPrefix) + qp + 'reg=' + salt)
      };
    }
    function signQuery(map) {
      var keys = Object.keys(map).sort();
      var acc = '';
      for (var i = 0; i < keys.length; i++) acc += keys[i] + '=' + asText(map[keys[i]]);
      return md5Digest(acc + salt);
    }
    function serializeQuery(map) {
      return Object.keys(map).map(function (k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(asText(map[k]));
      }).join('&');
    }
    function ensureHosts() {
      if (hostBc && hostKs) return { bc: hostBc, ks: hostKs };
      var doc = parseJsonLenient(fetchStrict(cfg.originUrl, { headers: buildHeaders(), timeout: 8000 }).content);
      var d = isMap(doc) && isMap(doc.data) ? doc.data : {};
      var bc = (asText(d.bc) || asText(d.ks)).replace(/\/+$/, '');
      var ks = (asText(d.ks) || asText(d.bc)).replace(/\/+$/, '');
      if (!/^https?:\/\//i.test(bc) || !/^https?:\/\//i.test(ks)) abort('drpy_source_unavailable');
      hostBc = bc;
      hostKs = ks;
      return { bc: hostBc, ks: hostKs };
    }

    __drpy.home = function () {
      var h = ensureHosts().bc;
      var p = { tag_id: '0', playlet_privacy: '1', operation: '1' };
      p.sign = signQuery(p);
      var doc = parseJsonLenient(fetchStrict(h + '/api/v1/playlet/index?' + serializeQuery(p), { headers: buildHeaders() }).content);
      var tags = isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.tag_items) ? doc.data.tag_items : [];
      var classes = tags.map(function (it) {
        if (!isMap(it) || !asText(it.tag_id)) return null;
        return { type_id: asText(it.tag_id), type_name: asText(it.tag_name) };
      }).filter(Boolean);
      return { class: classes, filters: {} };
    };
    __drpy.category = function (tid, pg) {
      var h = ensureHosts().bc;
      var page = Math.max(1, Number(pg) || 1);
      var p = { tag_id: asText(tid || '0'), playlet_privacy: '1', operation: '1', next_id: String((page - 1) * 10) };
      p.sign = signQuery(p);
      var doc = parseJsonLenient(fetchStrict(h + '/api/v1/playlet/index?' + serializeQuery(p), { headers: buildHeaders() }).content);
      var rows = isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : [];
      var list = rows.map(function (it) {
        if (!isMap(it) || !asText(it.playlet_id)) return null;
        return {
          vod_id: asText(it.playlet_id),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.image_link),
          vod_remarks: it.total_episode_num ? (asText(it.total_episode_num) + '集') : ''
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 10, total: 999, list: list };
    };
    __drpy.homeVod = function () { return { list: __drpy.category('0', 1).list }; };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var h = ensureHosts().bc;
      var page = Math.max(1, Number(pg) || 1);
      var p = { page: String(page), wd: kw, read_preference: '0', track_id: asText(cfg.trackId) };
      p.sign = signQuery(p);
      var doc = parseJsonLenient(fetchStrict(h + '/api/v1/playlet/search?' + serializeQuery(p), { headers: buildHeaders() }).content);
      var rows = isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : [];
      var list = rows.map(function (it) {
        if (!isMap(it) || !asText(it.id || it.playlet_id)) return null;
        return {
          vod_id: asText(it.id || it.playlet_id),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.image_link),
          vod_remarks: asText(it.total_num)
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var h = ensureHosts().ks;
      var pid = asText(vid).trim();
      var p = { playlet_id: pid };
      p.sign = signQuery(p);
      var doc = parseJsonLenient(fetchStrict(h + '/player/api/v1/playlet/info?' + serializeQuery(p), { headers: buildHeaders() }).content);
      var d = isMap(doc) && isMap(doc.data) ? doc.data : {};
      var eps = (Array.isArray(d.play_list) ? d.play_list : []).map(function (ep, idx) {
        if (!isMap(ep) || !asText(ep.video_url)) return null;
        return cleanEpTitle(ep.sort || (idx + 1)) + '$' + asText(ep.video_url);
      }).filter(Boolean);
      return {
        list: [{
          vod_id: pid,
          vod_name: asText(d.title),
          vod_pic: sanitizePoster(d.image_link),
          vod_content: stripMarkup(d.intro),
          vod_play_from: eps.length ? '播放' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id)).url, header: { 'User-Agent': asText(cfg.playUserAgent || 'Dalvik/2.1.0') } };
    };
  };

  // ---- Adapter 16: wexkuwoa-v1 ----
  ADAPTERS['wexkuwoa-v1'] = function () {
    var hdrs = { Referer: asText(cfg.referer), 'User-Agent': asText(cfg.userAgent) };
    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '华语男' }, { type_id: '2', type_name: '华语女' },
          { type_id: '3', type_name: '华语组合' }, { type_id: '4', type_name: '日韩男' },
          { type_id: '5', type_name: '日韩女' }, { type_id: '6', type_name: '日韩组合' },
          { type_id: '7', type_name: '欧美男' }, { type_id: '8', type_name: '欧美女' },
          { type_id: '9', type_name: '欧美组合' }, { type_id: '0', type_name: '其他' }
        ],
        filters: {}
      };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var cid = asText(tid || '1');
      var doc = parseJsonLenient(fetchStrict(cfg.originUrl + encodeURIComponent(cid) + '&prefix=&pn=' + page + '&rn=30', { headers: hdrs }).content);
      var rows = isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.artistList) ? doc.data.artistList : [];
      var list = rows.map(function (it) {
        if (!isMap(it) || !it.id) return null;
        return {
          vod_id: String(it.id),
          vod_name: asText(it.name),
          vod_pic: sanitizePoster(it.pic300 || it.pic || it.pic120),
          vod_remarks: ''
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 30 ? page + 1 : page, limit: 30, total: 999, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('1', 1); };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(30);
      var page = Math.max(1, Number(pg) || 1);
      var doc = parseJsonLenient(fetchStrict(cfg.searchUrl + page + '&rn=30&all=' + encodeURIComponent(kw) + '&vipver=1&ft=artist&encoding=utf8&rformat=json&mobi=1', { headers: hdrs }).content);
      var picBase = asText((doc && doc.BASEPICPATH) || cfg.searchPicBase);
      var rows = isMap(doc) && Array.isArray(doc.abslist) ? doc.abslist : [];
      var list = rows.map(function (it) {
        var aid = asText(it && (it.ARTISTID || it.DC_TARGETID));
        if (!aid) return null;
        var pic = asText(it.hts_PICPATH || it.PICPATH);
        if (pic && !/^https?:\/\//i.test(pic)) pic = picBase + pic.replace(/^\/+/, '');
        return {
          vod_id: aid,
          vod_name: asText(it.ARTIST),
          vod_pic: sanitizePoster(pic),
          vod_remarks: it.SONGNUM ? ('歌曲 : ' + asText(it.SONGNUM) + '首') : ''
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 30 ? page + 1 : page, limit: 30, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var aid = encodeURIComponent(asText(vid));
      var infoDoc = parseJsonLenient(fetchStrict(cfg.artistDetailUrl + aid, { headers: hdrs }).content);
      var artist = isMap(infoDoc) && isMap(infoDoc.data) ? infoDoc.data : {};
      var eps = [];
      for (var pn = 1; pn <= 2; pn++) {
        var mr = fetchSoft(cfg.artistMusicUrl + aid + '&pn=' + pn + '&rn=30', { headers: hdrs, timeout: 6000 });
        var mDoc = mr ? parseJsonLenient(mr.content) : null;
        var songs = isMap(mDoc) && isMap(mDoc.data) && Array.isArray(mDoc.data.list) ? mDoc.data.list : [];
        if (!songs.length) break;
        for (var i = 0; i < songs.length; i++) {
          var s = songs[i];
          if (!isMap(s) || !s.rid) continue;
          var label = asText(s.name || '歌曲') + (asText(s.album) ? (' - ' + asText(s.album)) : '');
          eps.push(cleanEpTitle(label) + '$' + String(s.rid));
        }
        if (songs.length < 30) break;
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(artist.name),
          vod_pic: sanitizePoster(artist.pic300 || artist.pic),
          vod_remarks: eps.length ? ('歌曲 : ' + eps.length + '首') : '',
          vod_content: stripMarkup(artist.info) || '暂无歌手简介',
          vod_play_from: eps.length ? '无损FLAC$$$高品质320K$$$标准128K' : '',
          vod_play_url: eps.length ? [eps.join('#'), eps.join('#'), eps.join('#')].join('$$$') : ''
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var rid = encodeURIComponent(asText(id).trim());
      var ladder = flag === '标准128K'
        ? [['128kmp3', 'mp3'], ['320kmp3', 'mp3'], ['2000kflac', 'flac']]
        : (flag === '高品质320K' ? [['320kmp3', 'mp3'], ['128kmp3', 'mp3']] : [['2000kflac', 'flac'], ['320kmp3', 'mp3'], ['128kmp3', 'mp3']]);
      var pHdrs = { 'User-Agent': 'Mozilla/5.0 (Linux; Android 10)', Referer: asText(cfg.playReferer) };
      for (var i = 0; i < ladder.length; i++) {
        var r = fetchSoft(cfg.mobiPlayUrl + rid + '&bitrate=' + ladder[i][0] + '&format=' + ladder[i][1], { headers: pHdrs, timeout: 6000 });
        var doc = r ? parseJsonLenient(r.content) : null;
        var u = isMap(doc) && isMap(doc.data) ? asText(doc.data.url).trim() : '';
        if (/^https?:\/\//i.test(u)) {
          return { parse: 0, url: resolveEndpoint(u).url, header: { 'User-Agent': asText(cfg.userAgent), Referer: asText(cfg.playReferer) } };
        }
      }
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 17: wexqingting-v1 ----
  ADAPTERS['wexqingting-v1'] = function () {
    var gqlHeaders = { Referer: asText(cfg.originUrl), 'User-Agent': asText(cfg.userAgent), 'Content-Type': 'application/json' };
    function runGql(query) {
      var r = fetchStrict(cfg.graphqlUrl, { method: 'POST', data: JSON.stringify({ query: query }), headers: gqlHeaders });
      var doc = parseJsonLenient(r.content);
      if (!isMap(doc)) abort('drpy_source_response');
      return isMap(doc.data) ? doc.data : {};
    }
    function mapStations(rows) {
      if (!Array.isArray(rows)) return [];
      return rows.map(function (it) {
        if (!isMap(it) || !it.id) return null;
        return {
          vod_id: String(it.id),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.cover || it.imgUrl),
          vod_remarks: asText(it.description || it.desc)
        };
      }).filter(Boolean);
    }

    __drpy.home = function () {
      var ids = ['436','434','217','99','3','5','7','83','19','31','44','59','69','85','111','129','139','151','169','187','202','239','254','257','259','281','291','316','327','351','357','308','342','433','442','429','439','432','441','430','431','440','438','435'];
      var names = ['曲艺','方言','广东','浙江','北京','天津','河北','上海','山西','内蒙古','辽宁','吉林','黑龙江','江苏','安徽','福建','江西','山东','河南','湖北','湖南','广西','海南','重庆','四川','贵州','云南','陕西','甘肃','宁夏','新疆','西藏','青海','资讯','音乐','交通','经济','文艺','都市','体育','双语','综合','生活','旅游'];
      return { class: ids.map(function (id, idx) { return { type_id: id, type_name: names[idx] }; }), filters: {} };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var cid = Number(tid) || 436;
      var data = runGql('{\n  radioPage(cid:' + cid + ', page:' + page + '){\n    contents\n  }\n}');
      var items = isMap(data.radioPage) && isMap(data.radioPage.contents) ? data.radioPage.contents.items : [];
      var list = mapStations(items);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('436', 1); };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return emptySearch(20);
      var page = Math.max(1, Number(pg) || 1);
      var data = runGql('{\n  searchResultsPage(keyword:' + JSON.stringify(kw) + ', page:' + page + ', include:"channel_live") {\n    searchData,\n    numFound\n  }\n}');
      var items = isMap(data.searchResultsPage) ? data.searchResultsPage.searchData : [];
      var list = mapStations(items);
      return { page: page, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var doc = parseJsonLenient(fetchStrict(cfg.detailApiUrl + encodeURIComponent(asText(vid)), {
        headers: { Referer: asText(cfg.originUrl), 'User-Agent': asText(cfg.userAgent) }
      }).content);
      var album = isMap(doc) && isMap(doc.data) && isMap(doc.data.album) ? doc.data.album : (isMap(doc) && isMap(doc.album) ? doc.album : {});
      var title = asText(album.title) || ('电台 ' + asText(vid));
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: title,
          vod_pic: sanitizePoster(album.cover),
          vod_content: stripMarkup(album.description),
          vod_play_from: '广播直播',
          vod_play_url: cleanEpTitle(title) + '$' + asText(vid)
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return {
        parse: 0,
        url: resolveEndpoint(asText(cfg.livePrefix) + encodeURIComponent(asText(id).trim()) + '/64k.mp3').url,
        header: { Referer: asText(cfg.originUrl), 'User-Agent': asText(cfg.userAgent) }
      };
    };
  };

  // ---- Adapter 18: wexsportguazi-v1 ----
  ADAPTERS['wexsportguazi-v1'] = function () {
    var hdrs = {
      'content-type': 'application/x-www-form-urlencoded',
      'User-Agent': asText(cfg.userAgent),
      'user-platform': 'null',
      'client-version': asText(cfg.clientVersion),
      'client-channel': '',
      'token': ''
    };
    function callEncrypted(url, payload) {
      var enc = aesCbcEnc(JSON.stringify(payload), asText(cfg.aesKey), asText(cfg.aesIv)).replace(/\s+/g, '');
      var r = fetchStrict(url, { method: 'POST', data: 'parameter=' + encodeURIComponent(enc), headers: hdrs });
      var doc = parseJsonLenient(r.content);
      var cipher = isMap(doc) && asText(doc.data) ? doc.data : (isMap(doc) && asText(doc.parameter) ? doc.parameter : '');
      if (cipher) {
        var inner = parseJsonLenient(aesCbcDec(cipher, asText(cfg.aesKey), asText(cfg.aesIv)));
        if (inner !== null) return inner;
      }
      return isMap(doc) && isMap(doc.data) ? doc.data : (doc || {});
    }
    function formatCst(ts) {
      var n = Number(ts);
      if (!n) return '';
      if (n < 1e12) n *= 1000;
      var d = new Date(n + 8 * 3600 * 1000);
      return ('0' + (d.getUTCMonth() + 1)).slice(-2) + '-' + ('0' + d.getUTCDate()).slice(-2) + ' ' + ('0' + d.getUTCHours()).slice(-2) + ':' + ('0' + d.getUTCMinutes()).slice(-2);
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: 'football', type_name: '足球' },
          { type_id: 'basketball', type_name: '篮球' },
          { type_id: 'hot', type_name: '热门' },
          { type_id: 'nba', type_name: 'NBA' }
        ],
        filters: {}
      };
    };
    __drpy.category = function (tid) {
      var presets = {
        nba: { frame: '0', hot: '0', tag: '37', type: '0' },
        hot: { frame: '0', hot: '1', tag: '0', type: '0' },
        football: { frame: '0', hot: '0', tag: '0', type: '1' },
        basketball: { frame: '0', hot: '0', tag: '0', type: '2' }
      };
      var d = callEncrypted(cfg.originUrl, presets[asText(tid)] || presets.hot);
      var rows = Array.isArray(d) ? d : (Array.isArray(d.list) ? d.list : []);
      var list = rows.map(function (it) {
        if (!isMap(it) || !it.mid) return null;
        var h = isMap(it.home) ? it.home : {};
        var v = isMap(it.visiting) ? it.visiting : {};
        var rem = [asText(it.event_name), Number(it.m_status) === 1 ? (asText(it.match_status_info) + ' ' + asText(it.score)) : formatCst(it.match_time)].filter(Boolean).join(' ');
        return {
          vod_id: String(it.mid),
          vod_name: asText(h.name) + ' vs ' + asText(v.name),
          vod_pic: sanitizePoster(h.logo || v.logo),
          vod_remarks: rem
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: list.length || 20, total: list.length, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('hot', 1); };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (vid) {
      var d = callEncrypted(cfg.detailApiUrl, { mid: asText(vid) });
      var h = isMap(d.home) ? d.home : {};
      var v = isMap(d.visiting) ? d.visiting : {};
      var lines = Array.isArray(d.live_line) ? d.live_line : [];
      var eps = lines.map(function (ln, idx) {
        var u = isMap(ln) ? asText(ln.m3u8 || ln.url) : '';
        if (!u) return null;
        return cleanEpTitle('线路' + (idx + 1) + (ln.name ? ('-' + asText(ln.name)) : '')) + '$' + u;
      }).filter(Boolean);
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(h.name) + ' vs ' + asText(v.name),
          vod_pic: sanitizePoster(h.logo || v.logo),
          vod_remarks: asText(d.match_status_info),
          vod_content: '不要相信视频中的任何广告',
          vod_play_from: eps.length ? '瓜子体育' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return {
        parse: 0,
        url: resolveEndpoint(asText(id)).url,
        header: { 'User-Agent': asText(cfg.playUserAgent || 'Lavf/57.83.100'), Referer: asText(cfg.playReferer) }
      };
    };
  };

  // ---- Adapter 19: wexkafei-v1 ----
  ADAPTERS['wexkafei-v1'] = function () {
    var hdrs = { referer: asText(cfg.originUrl), 'User-Agent': asText(cfg.userAgent) };
    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '足球' },
          { type_id: '2', type_name: '篮球' },
          { type_id: 'all', type_name: '全部' },
          { type_id: 'hot', type_name: '热门' }
        ],
        filters: {}
      };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var doc = parseJsonLenient(fetchStrict(cfg.scheduleUrl + page + '&type=' + encodeURIComponent(asText(tid || 'all')) + '&platform=h5', { headers: hdrs }).content);
      var rows = isMap(doc) && Array.isArray(doc.data) ? doc.data
        : (isMap(doc) && isMap(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : []);
      var list = [];
      for (var i = 0; i < rows.length; i++) {
        var it = rows[i];
        if (!isMap(it)) continue;
        var anchors = Array.isArray(it.archors) ? it.archors : (isMap(it.archor) ? [it.archor] : []);
        var rid = (anchors[0] && asText(anchors[0].room_id)) || asText(it.room_id);
        if (!rid) continue;
        var statusText = asText(it.status) === 'live'
          ? (asText(it.home_score) + ':' + asText(it.away_score) + ' 直播中')
          : (asText(it.start_time) + ' 未开赛');
        list.push({
          vod_id: rid,
          vod_name: asText(it.home_team) + ' vs ' + asText(it.away_team),
          vod_pic: sanitizePoster(it.home_team_logo),
          vod_remarks: (asText(it.league_name) ? (asText(it.league_name) + ' ') : '') + statusText
        });
      }
      var total = Number(doc && doc.total) || list.length;
      return { page: page, pagecount: Math.max(1, Math.ceil(total / 30)), limit: 30, total: total, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('all', 1); };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (vid) {
      var doc = parseJsonLenient(fetchStrict(cfg.roomUrl + encodeURIComponent(asText(vid)), { headers: hdrs }).content);
      var data = isMap(doc) && isMap(doc.data) ? doc.data : {};
      var info = isMap(data.room_info) ? data.room_info : data;
      var eps = [];
      var buckets = ['signals', 'external_signals', 'external_signals_h5'];
      for (var b = 0; b < buckets.length; b++) {
        var arr = data[buckets[b]];
        if (!Array.isArray(arr)) continue;
        for (var i = 0; i < arr.length; i++) {
          var sig = arr[i];
          var u = isMap(sig) ? asText(sig.stream_url || sig.url).trim() : '';
          if (u) eps.push(cleanEpTitle(asText(sig.name) || ('线路' + (eps.length + 1))) + '$' + u);
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(info.title) || ('直播间 ' + asText(vid)),
          vod_pic: sanitizePoster(info.avatar, cfg.originUrl),
          vod_content: '不要相信视频中的任何广告',
          vod_play_from: eps.length ? '咖啡体育' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id)).url, header: hdrs };
    };
  };

  // ---- Adapter 20: wexkanqiutong-v1 ----
  ADAPTERS['wexkanqiutong-v1'] = function () {
    var hdrs = { 'User-Agent': asText(cfg.userAgent) };
    __drpy.home = function () {
      return {
        class: [
          { type_id: '-1', type_name: '全部' },
          { type_id: '1', type_name: '足球' },
          { type_id: '2', type_name: '篮球' }
        ],
        filters: {}
      };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var navId = asText(tid) === '-1' ? '' : asText(tid || '');
      var doc = parseJsonLenient(fetchStrict(cfg.originUrl + encodeURIComponent(navId) + '&roomId=&word=&page=' + page + '&pageSize=30&channelId=3&platform=1', { headers: hdrs }).content);
      var d = isMap(doc) && isMap(doc.data) ? doc.data : {};
      var rows = Array.isArray(d.list) ? d.list : [];
      var list = rows.map(function (it) {
        if (!isMap(it) || !it.roomId) return null;
        return {
          vod_id: String(it.roomId),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.cover),
          vod_remarks: asText(it.navName)
        };
      }).filter(Boolean);
      return { page: page, pagecount: Number(d.pages) || 1, limit: 30, total: Number(d.total) || list.length, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('-1', 1); };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (vid) {
      var doc = parseJsonLenient(fetchStrict(cfg.detailApiUrl + encodeURIComponent(asText(vid)) + '&channelId=3&platform=1', { headers: hdrs }).content);
      var d = isMap(doc) && isMap(doc.data) ? doc.data : {};
      var eps = [];
      if (asText(d.pushUrl)) eps.push('flv$' + asText(d.pushUrl));
      if (asText(d.pullUrl)) eps.push('m3u8$' + asText(d.pullUrl));
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(d.title),
          vod_pic: sanitizePoster(d.cover),
          vod_remarks: asText(d.nickName),
          vod_content: '不要相信视频中的任何广告',
          vod_play_from: eps.length ? '看球通' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id)).url, header: hdrs };
    };
  };

  // ---- Adapter 21: wexkanqiu-v1 ----
  ADAPTERS['wexkanqiu-v1'] = function () {
    var host = (asText(cfg.extText).match(/^https?:\/\/[^\s|,;]+/i) ? asText(cfg.extText).split(/[|,;\s]+/)[0] : asText(cfg.defaultHost)).replace(/\/+$/, '');
    var hdrs = { 'User-Agent': asText(cfg.userAgent), Referer: host + '/' };
    function decryptXxteaB64(dataB64, keyStr) {
      var wa = CryptoJS.enc.Base64.parse(asText(dataB64).trim().replace(/\s+/g, ''));
      var raw = new Uint8Array(wa.sigBytes);
      for (var i = 0; i < wa.sigBytes; i++) {
        raw[i] = (wa.words[i >>> 2] >>> (24 - (i & 3) * 8)) & 0xff;
      }
      if (!raw.length) return '';
      function bytesToWords(bytes) {
        var count = (bytes.length & 3) === 0 ? (bytes.length >>> 2) : ((bytes.length >>> 2) + 1);
        var words = new Uint32Array(count);
        for (var idx = 0; idx < bytes.length; idx++) words[idx >>> 2] |= bytes[idx] << ((idx & 3) << 3);
        return words;
      }
      var v = bytesToWords(raw);
      var keyBytes = new Uint8Array(16);
      for (var ki = 0; ki < 16 && ki < keyStr.length; ki++) keyBytes[ki] = keyStr.charCodeAt(ki) & 0xff;
      var k = bytesToWords(keyBytes);
      var n = v.length - 1;
      if (n < 1) return '';
      var delta = 0x9E3779B9;
      var rounds = Math.floor(6 + 52 / (n + 1));
      var sum = (rounds * delta) >>> 0;
      var y = v[0], z;
      while (sum !== 0) {
        var e = (sum >>> 2) & 3;
        for (var p = n; p > 0; p--) {
          z = v[p - 1];
          var mx = (((z >>> 5) ^ (y << 2)) + ((y >>> 3) ^ (z << 4))) ^ ((sum ^ y) + (k[(p & 3) ^ e] ^ z));
          y = v[p] = (v[p] - mx) >>> 0;
        }
        z = v[n];
        var mx0 = (((z >>> 5) ^ (y << 2)) + ((y >>> 3) ^ (z << 4))) ^ ((sum ^ y) + (k[e] ^ z));
        y = v[0] = (v[0] - mx0) >>> 0;
        sum = (sum - delta) >>> 0;
      }
      var msgLen = v[n];
      var maxLen = n * 4;
      if (msgLen < 0 || msgLen > maxLen) msgLen = maxLen;
      var out = new Uint8Array(msgLen);
      for (var bi = 0; bi < msgLen; bi++) out[bi] = (v[bi >>> 2] >>> ((bi & 3) << 3)) & 0xff;
      if (typeof TextDecoder === 'function') {
        try { return new TextDecoder('utf-8').decode(out); } catch (_) {}
      }
      var bin = '';
      for (var oi = 0; oi < out.length; oi++) bin += String.fromCharCode(out[oi]);
      try { return decodeURIComponent(escape(bin)); } catch (_) { return bin; }
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '8', type_name: '足球直播' },
          { type_id: '21', type_name: '其他直播' },
          { type_id: '', type_name: '全部直播' },
          { type_id: '1', type_name: '篮球直播' }
        ],
        filters: parseJsonLenient(cfg.filtersJson) || {}
      };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var cat = asText((extend && extend.cateId) || tid);
      var url = cat ? (host + '/match/' + encodeURIComponent(cat) + '/live') : (host + '/');
      var html = fetchStrict(url, { headers: hdrs }).content;
      var nodes = pdfa(html, '.list-group-item');
      var list = nodes.map(function (it) {
        var href = pdfh(it, '.btn.btn-primary&&href') || pdfh(it, 'a[href*="/match/"]&&href');
        var title = stripMarkup(pdfh(it, '.row.d-none&&Html') || pdfh(it, '.row&&Html') || pdfh(it, '.list-group-item&&Text'));
        if (!href || !title) return null;
        var status = pdfh(it, '.btn.btn-primary&&Text') || pdfh(it, '.btn.btn-default&&Text') || '直播';
        var img = pdfh(it, 'img&&data-src') || pdfh(it, 'img&&src') || asText(cfg.defaultPic);
        return { vod_id: href, vod_name: title, vod_pic: sanitizePoster(img, host + '/'), vod_remarks: status };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: list.length || 20, total: list.length, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category('', 1, true, {}); };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (id) {
      var pageUrl = resolveEndpoint(id, host + '/').url;
      var html = fetchStrict(pageUrl, { headers: hdrs }).content;
      var sourceUrl = /\/play\/?$/.test(pageUrl) ? pageUrl.replace(/\/play\/?$/, '/source') : (pageUrl.replace(/\/$/, '') + '-links');
      var eps = [];
      var lr = fetchSoft(sourceUrl, { timeout: 6000, headers: Object.assign({ 'X-Requested-With': 'XMLHttpRequest', Referer: pageUrl }, hdrs) });
      if (lr && lr.code === 200 && asText(lr.content)) {
        var outer = parseJsonLenient(lr.content);
        var payload = lr.content.trim().replace(/^jsonp\(/i, '').replace(/\);?$/, '').replace(/^"+|"+$/g, '');
        if (isMap(outer) && typeof outer.data === 'string' && outer.data.length > 8) {
          try { payload = decodeB64(outer.data.slice(6, -2)); } catch (_) {}
        } else if (payload.charAt(0) !== '{' && payload.charAt(0) !== '[') {
          try { payload = decryptXxteaB64(payload, asText(cfg.xxteaKey)); } catch (_) {}
        }
        var parsed = parseJsonLenient(payload);
        var arr = Array.isArray(parsed) ? parsed
          : (isMap(parsed) && Array.isArray(parsed.links) ? parsed.links : (isMap(parsed) && Array.isArray(parsed.data) ? parsed.data : []));
        arr = arr.slice().sort(function (a, b) {
          var ad = isMap(a) && asText(a.url).indexOf('?url=') >= 0 ? 0 : 1;
          var bd = isMap(b) && asText(b.url).indexOf('?url=') >= 0 ? 0 : 1;
          return ad - bd;
        });
        for (var i = 0; i < arr.length; i++) {
          var lk = arr[i];
          if (isMap(lk) && (lk.url || lk.id)) {
            eps.push(cleanEpTitle(lk.name || ('线路' + (i + 1))) + '$' + asText(lk.url || lk.id));
          }
        }
      }
      if (!eps.length) {
        pdfa(html, 'a[data-url], .play-btn, a[href*="play"]').forEach(function (a, idx) {
          var du = pdfh(a, 'a&&data-url') || pdfh(a, 'a&&href');
          var nm = pdfh(a, 'a&&Text') || ('线路' + (idx + 1));
          if (du) eps.push(cleanEpTitle(nm) + '$' + du);
        });
      }
      return {
        list: [{
          vod_id: asText(id),
          vod_name: stripMarkup(pdfh(html, 'title&&Text')) || '体育直播',
          vod_pic: sanitizePoster(pdfh(html, 'img.team-logo&&src') || asText(cfg.defaultPic), host + '/'),
          vod_content: '不要相信视频中的任何广告',
          vod_play_from: eps.length ? '看球直播' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id).trim();
      var target = raw;
      if (raw.indexOf('?url=') >= 0) {
        var q = raw.slice(raw.indexOf('?url=') + 5);
        try { target = decodeURIComponent(q); } catch (_) { target = q; }
      }
      if (isStreamUrl(target)) return { parse: 0, url: resolveEndpoint(target, host + '/').url, header: hdrs };
      var pageUrl = resolveEndpoint(target, host + '/').url;
      var html = fetchStrict(pageUrl, { headers: hdrs }).content;
      var encHit = /encodedStr\s*=\s*'([^']+)'/.exec(html);
      if (!encHit) {
        var subHit = /src=['"]([^'"]+?)['"]\s*\+\s*id/.exec(html);
        if (subHit && pageUrl.indexOf('?id=') >= 0) {
          var idVal = pageUrl.split('?id=')[1].split('&')[0];
          var subUrl = resolveEndpoint(subHit[1] + idVal, pageUrl).url;
          html = fetchStrict(subUrl, { headers: Object.assign({}, hdrs, { Referer: pageUrl }) }).content;
          encHit = /encodedStr\s*=\s*'([^']+)'/.exec(html);
        }
      }
      if (encHit && encHit[1]) {
        try {
          var dec = decryptXxteaB64(encHit[1], asText(cfg.xxteaKey));
          var obj = parseJsonLenient(dec);
          var resolved = isMap(obj) ? asText(obj.url).trim() : dec.trim();
          if (/^https?:\/\//i.test(resolved)) {
            return { parse: 0, url: resolveEndpoint(resolved).url, header: { 'User-Agent': asText(cfg.userAgent), Referer: pageUrl } };
          }
        } catch (_) {}
      }
      var direct = /["'](https?:\/\/[^"']+\.(?:m3u8|flv|mp4)[^"']*)["']/i.exec(html);
      if (direct && direct[1]) {
        return { parse: 0, url: resolveEndpoint(direct[1]).url, header: { 'User-Agent': asText(cfg.userAgent), Referer: pageUrl } };
      }
      abort('drpy_media_unresolved');
    };
  };

  // ---- Adapter 22: wexwwe-v1 ----
  ADAPTERS['wexwwe-v1'] = function () {
    var hdrs = { Referer: asText(cfg.referer), 'User-Agent': asText(cfg.userAgent) };
    var cursors = {};
    __drpy.home = function () {
      return {
        class: [
          { type_id: asText(cfg.id0), type_name: 'AEW' },
          { type_id: asText(cfg.id1), type_name: 'TNA' },
          { type_id: asText(cfg.id2), type_name: 'WWE-SD' },
          { type_id: asText(cfg.id3), type_name: 'WWE-PPV' },
          { type_id: asText(cfg.id4), type_name: 'WWE-RAW' },
          { type_id: asText(cfg.id5), type_name: 'WWE-NXT' }
        ],
        filters: {}
      };
    };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var cid = asText(tid || cfg.id4);
      var cursor = page > 1 ? asText(cursors[cid + ':' + page]) : '';
      var url = cursor
        ? (asText(cfg.originUrl) + encodeURIComponent(cid) + '&count=10&begin_msgid=' + encodeURIComponent(cursor) + '&begin_itemidx=1&f=json')
        : (asText(cfg.originUrl).replace('action=paging', 'action=getalbum') + encodeURIComponent(cid) + '&f=json');
      var doc = parseJsonLenient(fetchStrict(url, { headers: hdrs }).content);
      var resp = isMap(doc) && isMap(doc.getalbum_resp) ? doc.getalbum_resp : {};
      var rows = Array.isArray(resp.article_list) ? resp.article_list : [];
      var lastMsg = '';
      var list = rows.map(function (it) {
        if (!isMap(it) || !asText(it.url)) return null;
        if (asText(it.msgid)) lastMsg = asText(it.msgid);
        var artUrl = asText(it.url).split('#')[0];
        return {
          vod_id: asText(it.vid) + '|||' + artUrl + '|||' + asText(it.cover_img_1_1),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.cover_img_1_1),
          vod_remarks: ''
        };
      }).filter(Boolean);
      if (lastMsg) cursors[cid + ':' + (page + 1)] = lastMsg;
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 10, total: 999, list: list };
    };
    __drpy.homeVod = function () { return __drpy.category(asText(cfg.id4), 1); };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (vid) {
      var parts = asText(vid).split('|||');
      var wxVid = parts.length >= 3 ? asText(parts[0]).trim() : '';
      var articleUrl = resolveEndpoint((parts.length >= 3 ? parts[1] : parts[0]).split('#')[0]).url;
      var pic = sanitizePoster(parts.length >= 3 ? parts[2] : parts[1]);
      var html = fetchStrict(articleUrl, { headers: hdrs }).content;
      var title = stripMarkup(pdfh(html, '#js_video_page_title&&Text') || pdfh(html, 'meta[property="og:title"]&&content') || pdfh(html, 'title&&Text'));
      var idx = html.indexOf('mp_video_trans_info:');
      var eps = [];
      if (idx >= 0) {
        var start = html.indexOf('[', idx);
        var depth = 0, end = -1;
        if (start >= 0) {
          for (var i = start; i < html.length && i < start + 60000; i++) {
            var ch = html.charAt(i);
            if (ch === '[') depth++;
            else if (ch === ']') { depth--; if (depth === 0) { end = i; break; } }
          }
        }
        if (start >= 0 && end > start) {
          var chunks = html.slice(start, end + 1).split(/\}\s*,\s*\{/);
          for (var j = 0; j < chunks.length; j++) {
            var c = chunks[j];
            var uM = /url\s*:\s*(?:JsDecode\()?['"]([^'"]+)['"]/.exec(c);
            var qM = /video_quality_wording\s*:\s*(?:JsDecode\()?['"]([^'"]+)['"]/.exec(c);
            var fM = /format_id\s*:\s*['"]?(\d+)['"]?/.exec(c);
            if (!uM || !uM[1]) continue;
            var vu = uM[1].replace(/\\x26amp;/g, '&').replace(/\\x26/g, '&').replace(/&amp;/g, '&').replace(/\\\//g, '/').replace(/\\/g, '');
            if (vu.indexOf('&vid=') < 0) {
              if (wxVid) vu += '&vid=' + wxVid;
              else if (fM && fM[1]) vu += '&vid=' + fM[1];
            }
            eps.push(cleanEpTitle((qM && qM[1]) || ('画质' + (j + 1))) + '$' + vu);
          }
        }
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: title || 'WWE赛事',
          vod_pic: pic,
          vod_play_from: eps.length ? 'WWE直播' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(asText(id)).url, header: hdrs };
    };
  };

  var installAdapter = ADAPTERS[asText(cfg && cfg.adapter)];
  if (typeof installAdapter !== 'function') abort('drpy_source_unavailable');
  installAdapter();
}

module.exports = function wexVodRule(config) {
  if (!config || !VOD_WEX_ADAPTERS.includes(config.adapter) || !/^https?:\/\//.test(config.origin)) {
    throw new Error('endpoint configuration required');
  }
  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule={title:' + JSON.stringify(config.adapter) + ',host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:12000,预处理:"js:rule._install();",_install:' + installKinoWexVod.toString() + '};';
};
