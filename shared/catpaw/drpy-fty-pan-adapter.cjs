// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const SUPPORTED_PAN_ADAPTERS = Object.freeze([
  'seedhub-v1', 'szps-v1', 'ypanso-v1', 'bpanso-v1', 'kkss-v1', 'uuss-v1'
]);

function installPanRuntime() {
  var DEFAULT_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36';
  var SUPPORTED_CLOUD_RE = /^https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)\//i;
  var ANY_CLOUD_RE = /^https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com|cloud\.189\.cn|(?:www\.)?123(?:pan|684|865|912)\.com|115(?:cdn)?\.com|caiyun\.139\.com)\//i;
  var PWD_EXTRACT_RE = /(?:提取码|访问码|密码|pwd|password|pass|code)[:：\s=]*([A-Za-z0-9]{4,8})/i;
  var PWD_QUERY_RE = /[?&](?:pwd|password|pass)=/i;
  var ARCHIVE_EXT_RE = /\.(?:zip|rar|7z|tar|gz)(?:\b|$)/i;
  var MEDIA_EXT_RE = /\.(?:mkv|mp4|ts|m3u8|mov|avi|flv|iso|m2ts)(?:\b|$)/i;

  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }
  function isPlainObject(val) {
    return Boolean(val) && typeof val === 'object' && !Array.isArray(val);
  }
  function asText(val) {
    return val === undefined || val === null || val === 'null' ? '' : String(val);
  }
  function cleanText(raw) {
    return asText(raw)
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"')
      .replace(/&amp;/g, '&')
      .replace(/&nbsp;/g, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }
  function decodeJson(raw) {
    var trimmed = asText(raw).trim();
    if (!trimmed) return null;
    try { return JSON.parse(trimmed); } catch (_) { return null; }
  }
  function b64EncodeUtf8(input) {
    return CryptoJS.enc.Base64.stringify(CryptoJS.enc.Utf8.parse(asText(input)));
  }
  function b64DecodeUtf8(encoded) {
    var norm = asText(encoded).trim().replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    return CryptoJS.enc.Base64.parse(norm).toString(CryptoJS.enc.Utf8);
  }
  function detectChallenge(body, status) {
    var text = asText(body);
    if (!text) return false;
    if (/(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|<title>\s*Just a moment\.\.\.\s*<\/title>|Attention Required!\s*\|\s*Cloudflare|Checking your browser|正在验证您的浏览器|系统安全验证|verify you are human|请完成滑块验证|verifySlider|验证码不正确)/i.test(text)) {
      return true;
    }
    var statusNum = Number(status) || 0;
    var isBlocked = statusNum === 401 || statusNum === 403 || statusNum === 429 || statusNum === 503;
    var hasKnownContent = /(?:\/voddetail\/|\/vodplay\/|\/vod\/detail\/|module-item|module-search-item|module-card-item|vod-item|"merged_by_type"\s*:|"disk_id"\s*:)/i.test(text);
    if (!isBlocked && (text.length >= 24000 || hasKnownContent)) return false;
    return /(?:challenges\.cloudflare\.com|cf-turnstile|人机验证)/i.test(text) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(text);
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
    if (!cand || /^data:/i.test(cand) || /(?:sogoucdn\.com|imagehub\.cc|\/loading\.|\/lazyload\.|\/nopic|\/none\.|\/blank\.|\/default_pic)/i.test(cand)) {
      return '';
    }
    if (cand.indexOf('//') === 0) cand = 'https:' + cand;
    try {
      var resolved = joinUrl(baseUrl || (cfg.origin + '/'), cand);
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(resolved) && !/[\x00-\x20\x7f\\]/.test(resolved) ? resolved : '';
    } catch (_) {
      return '';
    }
  }
  function requestText(url, options) {
    var endpoint = resolveEndpoint(url).url;
    var response;
    try {
      response = req(endpoint, Object.assign({ timeout: 9000 }, options || {}));
    } catch (err) {
      abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable');
    }
    if (!response || typeof response.content !== 'string') abort('drpy_source_unavailable');
    if (detectChallenge(response.content, response.code)) abort('drpy_verification_required');
    return { body: response.content, headers: response.headers || {}, code: response.code || 0 };
  }

  function isCloudLink(url) { return ANY_CLOUD_RE.test(asText(url).trim()); }
  function isSupportedCloud(url) { return SUPPORTED_CLOUD_RE.test(asText(url).trim()); }
  function cloudProviderLabel(url) {
    var lower = asText(url).toLowerCase();
    if (lower.indexOf('pan.quark.cn') >= 0) return '夸克网盘';
    if (lower.indexOf('drive.uc.cn') >= 0 || lower.indexOf('fast.uc.cn') >= 0) return 'UC网盘';
    if (lower.indexOf('pan.baidu.com') >= 0) return '百度网盘';
    if (lower.indexOf('aliyundrive.com') >= 0 || lower.indexOf('alipan.com') >= 0) return '阿里云盘';
    if (lower.indexOf('cloud.189.cn') >= 0) return '天翼云盘';
    if (lower.indexOf('123pan.com') >= 0 || lower.indexOf('123684.com') >= 0 || lower.indexOf('123865.com') >= 0 || lower.indexOf('123912.com') >= 0) return '123云盘';
    if (lower.indexOf('115.com') >= 0 || lower.indexOf('115cdn.com') >= 0) return '115网盘';
    if (lower.indexOf('caiyun.139.com') >= 0) return '移动云盘';
    return '网盘分享';
  }
  function normalizeShareInput(rawUrl) {
    var s = asText(rawUrl).trim().replace(/\\\//g, '/').replace(/&amp;/g, '&');
    if (/^https?%3A%2F%2F/i.test(s)) {
      try { s = decodeURIComponent(s); } catch (_) {}
    }
    var fragMatch = /#(\/list\/share\/[^\s"'<>?&]+)/i.exec(s);
    var urlMatch = /(https?:\/\/[^\s"'<>#]+)/i.exec(s);
    return {
      raw: s,
      url: urlMatch ? urlMatch[1].replace(/[\\),.;]+$/, '') : '',
      fragment: fragMatch ? fragMatch[1] : ''
    };
  }
  function buildMmShareUri(rawUrl, rawPwd) {
    var parsed = normalizeShareInput(rawUrl);
    var u = parsed.url || parsed.raw;
    var pwd = asText(rawPwd).trim();
    if (!pwd) {
      var m = PWD_EXTRACT_RE.exec(parsed.raw);
      if (m) pwd = m[1];
    }
    if (pwd && /^[A-Za-z0-9]{4,8}$/.test(pwd) && !PWD_QUERY_RE.test(u)) {
      u += (u.indexOf('?') >= 0 ? '&' : '?') + 'pwd=' + encodeURIComponent(pwd);
    }
    if (parsed.fragment && u.indexOf('#') < 0) u += '#' + parsed.fragment;
    return 'mmshare://' + u;
  }
  function collectShare(list, dedup, rawUrl, rawPwd, rawLabel) {
    var parsed = normalizeShareInput(rawUrl);
    if (!parsed.url || !isCloudLink(parsed.url)) return;
    var pwd = asText(rawPwd).trim();
    if (!pwd) {
      var pm = PWD_EXTRACT_RE.exec(parsed.raw + ' ' + asText(rawLabel || ''));
      if (pm) pwd = pm[1];
    }
    var label = cleanText(rawLabel || '');
    var fullUrl = parsed.fragment ? (parsed.url + '#' + parsed.fragment) : parsed.url;
    var key = parsed.url.split('?')[0] + (parsed.fragment ? ('#' + parsed.fragment) : '');
    var existing = dedup[key];
    if (existing) {
      if (pwd && !existing.pwd && !PWD_QUERY_RE.test(existing.url)) existing.pwd = pwd;
      if (PWD_QUERY_RE.test(parsed.url) && !PWD_QUERY_RE.test(existing.url)) existing.url = fullUrl;
      if (label && (!existing.label || /^https?:\/\//i.test(existing.label))) existing.label = label;
      return;
    }
    var item = { url: fullUrl, pwd: pwd, label: label };
    dedup[key] = item;
    list.push(item);
  }
  function packPanId(payload) {
    return 'pan1:' + b64EncodeUtf8(JSON.stringify(payload));
  }
  function unpackPanId(rawId) {
    var s = asText(rawId).trim();
    if (s.indexOf('pan1:') === 0) {
      var parsed = decodeJson(b64DecodeUtf8(s.slice(5)));
      if (isPlainObject(parsed)) return parsed;
    }
    var direct = decodeJson(s);
    if (isPlainObject(direct)) return direct;
    return { title: '网盘资源', url: s, pwd: '' };
  }
  function buildShareTabs(shares) {
    var preferSupported = false;
    for (var i = 0; i < shares.length; i++) {
      if (shares[i] && isSupportedCloud(shares[i].url)) {
        preferSupported = true;
        break;
      }
    }
    var buckets = Object.create(null);
    var order = [];
    var seenMm = Object.create(null);
    for (var idx = 0; idx < shares.length; idx++) {
      var entry = shares[idx];
      var link = asText(entry && entry.url).trim();
      if (!link) continue;
      if (preferSupported ? !isSupportedCloud(link) : !isCloudLink(link)) continue;
      var mmUri = buildMmShareUri(link, entry.pwd);
      if (seenMm[mmUri]) continue;
      seenMm[mmUri] = true;
      var provider = cloudProviderLabel(link);
      if (!buckets[provider]) {
        buckets[provider] = [];
        order.push(provider);
      }
      var lbl = cleanText(entry.label || '').replace(/[$#]/g, ' ').trim();
      if (!lbl || lbl.length > 60 || /^https?:\/\//i.test(lbl)) {
        lbl = '分享' + (buckets[provider].length + 1);
      }
      buckets[provider].push(lbl + '$' + mmUri);
    }
    var froms = [];
    var urls = [];
    for (var oi = 0; oi < order.length; oi++) {
      var name = order[oi];
      var items = buckets[name];
      if (items.length === 1) {
        froms.push(name);
        urls.push(items[0]);
      } else {
        for (var j = 0; j < items.length; j++) {
          froms.push(name + ' ' + (j + 1));
          urls.push(items[j]);
        }
      }
    }
    return { froms: froms, urls: urls };
  }
  function scanInlineCloudLinks(html, shares, dedup) {
    var normalized = asText(html).replace(/\\\//g, '/');
    var re = /(https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)\/[^\s"'<>\\]+)/ig;
    var match;
    while ((match = re.exec(normalized)) !== null) {
      var windowText = normalized.slice(match.index, Math.min(normalized.length, match.index + 240));
      var pwdMatch = /(?:提取码|访问码|密码|pwd|password)[:：\s=]*([A-Za-z0-9]{4,8})/i.exec(windowText);
      collectShare(shares, dedup, match[1], pwdMatch ? pwdMatch[1] : '', '');
    }
  }
  function renderPackedShareDetail(id) {
    var info = unpackPanId(id);
    var mainUrl = asText(info.url).trim();
    if (!isSupportedCloud(mainUrl)) abort('drpy_media_unresolved');
    var title = cleanText(info.title) || '网盘资源';
    var shares = [{ url: mainUrl, pwd: asText(info.pwd || ''), label: title }];
    if (Array.isArray(info.backups)) {
      for (var i = 0; i < info.backups.length; i++) {
        if (isPlainObject(info.backups[i]) && isSupportedCloud(info.backups[i].url)) {
          shares.push(info.backups[i]);
        }
      }
    }
    var tabs = buildShareTabs(shares);
    return {
      list: [{
        vod_id: asText(id),
        vod_name: title,
        vod_pic: '',
        vod_content: title,
        vod_play_from: tabs.froms.join('$$$'),
        vod_play_url: tabs.urls.join('$$$')
      }]
    };
  }
  function playMmShareOnly(flag, id) {
    var val = asText(id);
    if (val.indexOf('mmshare://') === 0) return { parse: 0, url: val };
    abort('drpy_media_unresolved');
  }
  function firstExtUrl() {
    return cfg.extText && /^https?:\/\//i.test(cfg.extText) ? cfg.extText.split(/[|,;\s]+/)[0] : '';
  }

  function installSeedhub() {
    var host = asText(cfg.ext.host || cfg.ext.siteUrl || firstExtUrl() || cfg.defaultHost || cfg.origin).replace(/\/+$/, '');
    var headers = { 'User-Agent': DEFAULT_UA, Referer: host + '/' };

    function parseCards(html) {
      var cards = pdfa(html, 'div.cover-container div.cover');
      if (!cards.length) cards = pdfa(html, 'ul.movies li');
      var out = [];
      for (var i = 0; i < cards.length; i++) {
        var node = cards[i];
        var href = pdfh(node, 'a&&href');
        var name = cleanText(pdfh(node, 'img&&alt') || pdfh(node, 'a&&title') || pdfh(node, 'h2&&Text') || pdfh(node, 'a&&Text'));
        if (!href || !name) continue;
        out.push({
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(node, 'img&&data-src') || pdfh(node, 'img&&src'), host + '/'),
          vod_remarks: cleanText(pdfh(node, '.tag&&Text') || pdfh(node, 'span&&Text'))
        });
      }
      return out;
    }

    function followRedirect(href) {
      var target = resolveEndpoint(href, host + '/').url;
      if (isCloudLink(target)) return target;
      try {
        var body = requestText(target, { headers: headers, timeout: 6000 }).body;
        var mPan = /var\s+panLink\s*=\s*["']([^"']+)["']/i.exec(body);
        if (mPan && isCloudLink(mPan[1])) return mPan[1];
        var mData = /const\s+data\s*=\s*["']([A-Za-z0-9+/=_-]{16,})["']/i.exec(body);
        if (mData) {
          var decoded = b64DecodeUtf8(mData[1]);
          var obj = decodeJson(decoded);
          if (isPlainObject(obj) && isCloudLink(obj.url || obj.link)) return asText(obj.url || obj.link);
          if (isCloudLink(decoded)) return decoded.trim();
        }
        var mDirect = /(https?:\/\/(?:pan\.quark\.cn|drive\.uc\.cn|pan\.baidu\.com|(?:www\.)?(?:aliyundrive|alipan)\.com)\/[^\s"'<>\\]+)/i.exec(body);
        if (mDirect) return mDirect[1];
      } catch (_) {}
      return '';
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '剧集' },
          { type_id: '3', type_name: '动漫' }
        ]
      };
    };
    __drpy.homeVod = function () {
      var html = requestText(host + '/', { headers: headers, timeout: 8000 }).body;
      return { list: parseCards(html) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, parseInt(pg, 10) || 1);
      var ext = isPlainObject(extend) ? extend : {};
      var path;
      if (ext.type) {
        path = '/categories/' + encodeURIComponent(asText(tid)) + '/types/' + encodeURIComponent(asText(ext.type)) + '/movies/?page=' + page;
      } else if (ext.area || ext.year) {
        path = '/categories/' + encodeURIComponent(asText(tid)) + '/tags/' + encodeURIComponent(asText(ext.area || ext.year)) + '/movies/?page=' + page;
      } else {
        path = '/categories/' + encodeURIComponent(asText(tid)) + '/movies/?page=' + page;
      }
      if (asText(ext.by)) path += '&order=' + encodeURIComponent(asText(ext.by));
      var html = requestText(host + path, { headers: headers, timeout: 8000 }).body;
      var list = parseCards(html);
      return { page: page, pagecount: list.length ? page + 1 : page, limit: list.length, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { list: [] };
      var page = Math.max(1, parseInt(pg, 10) || 1);
      var html = requestText(host + '/s/' + encodeURIComponent(kw) + '/?page=' + page, { headers: headers, timeout: 8000 }).body;
      var list = parseCards(html);
      if (!list.length && page === 1) {
        html = requestText(host + '/?s=' + encodeURIComponent(kw), { headers: headers, timeout: 8000 }).body;
        list = parseCards(html);
      }
      return { list: list };
    };
    __drpy.detail = function (id) {
      var url = resolveEndpoint(id, host + '/').url;
      var html = requestText(url, { headers: headers, timeout: 8000 }).body;
      var anchors = pdfa(html, 'ul.pan-links li a');
      if (!anchors.length) anchors = pdfa(html, 'div.pan-links a');
      if (!anchors.length) anchors = pdfa(html, 'a[href*=link_start]');
      var shares = [];
      var dedup = Object.create(null);
      var hops = 0;
      for (var i = 0; i < anchors.length; i++) {
        var rawLink = pdfh(anchors[i], 'a&&data-link') || pdfh(anchors[i], 'a&&href');
        var label = cleanText(pdfh(anchors[i], 'a&&title') || pdfh(anchors[i], 'a&&Text'));
        if (!rawLink) continue;
        if (isCloudLink(rawLink)) {
          collectShare(shares, dedup, rawLink, '', label);
        } else if (hops < 8) {
          hops++;
          var resolved = followRedirect(rawLink);
          if (resolved) collectShare(shares, dedup, resolved, '', label);
        }
      }
      scanInlineCloudLinks(html, shares, dedup);
      var tabs = buildShareTabs(shares);
      return {
        list: [{
          vod_id: asText(id),
          vod_name: cleanText(pdfh(html, 'h1&&Text') || pdfh(html, 'title&&Text')) || asText(id),
          vod_pic: sanitizePoster(pdfh(html, 'div.cover img&&src') || pdfh(html, 'article img&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'div.summary&&Html') || pdfh(html, 'div.entry-content&&Html')),
          vod_play_from: tabs.froms.join('$$$'),
          vod_play_url: tabs.urls.join('$$$')
        }]
      };
    };
    __drpy.play = playMmShareOnly;
  }

  function installPansouJson() {
    var base = asText(cfg.ext.siteUrl || cfg.ext.host || firstExtUrl() || cfg.defaultHost || cfg.origin).replace(/\/+$/, '') + '/';
    var searchTemplate = asText(cfg.ext.searchApi || cfg.searchApiPath || 'api/search?kw=@').replace(/^\/+/, '');
    var loginPath = asText(cfg.loginPath || 'api/auth/login').replace(/^\/+/, '');
    var authToken = '';

    function buildAuthHeaders() {
      var headers = { 'User-Agent': DEFAULT_UA, Accept: 'application/json' };
      var creds = asText(cfg.ext.login || '').trim();
      if (creds && !authToken) {
        var sepIdx = creds.indexOf(creds.indexOf(':') >= 0 ? ':' : '-');
        if (sepIdx > 0) {
          try {
            var res = requestText(base + loginPath, {
              method: 'POST',
              headers: { 'User-Agent': DEFAULT_UA, 'Content-Type': 'application/json' },
              body: JSON.stringify({ username: creds.slice(0, sepIdx), password: creds.slice(sepIdx + 1) }),
              timeout: 6000
            });
            var parsed = decodeJson(res.body);
            var tk = asText((parsed && parsed.token) || (parsed && parsed.data && parsed.data.token) || '');
            if (tk) authToken = tk;
          } catch (_) {}
        }
      }
      if (authToken) headers.Authorization = 'Bearer ' + authToken;
      return headers;
    }

    function bucketOf(url) {
      var lower = asText(url).toLowerCase();
      if (lower.indexOf('pan.quark.cn') >= 0) return 'quark';
      if (lower.indexOf('pan.baidu.com') >= 0) return 'baidu';
      if (lower.indexOf('drive.uc.cn') >= 0 || lower.indexOf('fast.uc.cn') >= 0) return 'uc';
      if (lower.indexOf('aliyundrive.com') >= 0 || lower.indexOf('alipan.com') >= 0) return 'aliyun';
      return 'other';
    }

    __drpy.home = function () { return { class: [{ type_id: '1', type_name: '网盘搜索' }] }; };
    __drpy.homeVod = function () { return { list: [] }; };
    __drpy.category = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { list: [] };
      var rel = searchTemplate.indexOf('@') >= 0
        ? searchTemplate.replace('@', encodeURIComponent(kw))
        : (searchTemplate + encodeURIComponent(kw));
      if (rel.indexOf('api/search') >= 0 && rel.indexOf('cloud_types=') < 0) {
        rel += (rel.indexOf('?') >= 0 ? '&' : '?') + 'cloud_types=baidu,quark,uc,aliyun&res=merge';
      }
      var res = requestText(base + rel, { headers: buildAuthHeaders(), timeout: 11500 });
      var doc = decodeJson(res.body);
      if (!isPlainObject(doc)) return { list: [] };
      var payload = isPlainObject(doc.data) ? doc.data : doc;
      var kwLower = kw.toLowerCase();
      var order = ['quark', 'baidu', 'uc', 'aliyun'];
      var buckets = { quark: [], baidu: [], uc: [], aliyun: [], other: [] };
      var seen = Object.create(null);
      var hasKwHit = false;

      function pushCandidate(title, linkUrl, pwd, dt, extraFiles) {
        var u = asText(linkUrl).trim().replace(/\\\//g, '/');
        if (!isSupportedCloud(u)) return;
        var baseKey = u.split('?')[0];
        if (seen[baseKey]) {
          var nextPwd = asText(pwd || '').trim();
          if (nextPwd && !seen[baseKey].pwd) seen[baseKey].pwd = nextPwd;
          return;
        }
        var name = cleanText(title) || kw;
        var kwMatched = name.toLowerCase().indexOf(kwLower) >= 0;
        if (kwMatched) hasKwHit = true;
        var combined = name + ' ' + asText(extraFiles || '');
        var entry = {
          title: name,
          url: u,
          pwd: asText(pwd || '').trim(),
          dt: asText(dt || ''),
          archiveOnly: ARCHIVE_EXT_RE.test(combined) && !MEDIA_EXT_RE.test(combined),
          matchesKw: kwMatched
        };
        seen[baseKey] = entry;
        var bk = bucketOf(u);
        if (!buckets[bk]) { buckets[bk] = []; order.push(bk); }
        buckets[bk].push(entry);
      }

      if (isPlainObject(payload.merged_by_type)) {
        var typeKeys = Object.keys(payload.merged_by_type);
        for (var i = 0; i < typeKeys.length; i++) {
          var rows = payload.merged_by_type[typeKeys[i]];
          if (!Array.isArray(rows)) continue;
          for (var j = 0; j < rows.length; j++) {
            var it = rows[j];
            if (isPlainObject(it)) pushCandidate(it.note || it.title || kw, it.url || it.link, it.password || it.pwd, it.datetime || it.time, it.files);
          }
        }
      }
      if (Array.isArray(payload.results)) {
        for (var r = 0; r < payload.results.length; r++) {
          var row = payload.results[r];
          if (!isPlainObject(row)) continue;
          var rLinks = Array.isArray(row.links) ? row.links : [];
          for (var l = 0; l < rLinks.length; l++) {
            var lk = rLinks[l];
            if (isPlainObject(lk)) pushCandidate(row.title || kw, lk.url, lk.password || lk.pwd, lk.datetime || row.datetime, row.content);
          }
        }
      }
      if (buckets.other.length && order.indexOf('other') < 0) order.push('other');

      var ranked = Object.create(null);
      for (var bi = 0; bi < order.length; bi++) {
        var key = order[bi];
        var arr = (buckets[key] || []).filter(function (x) { return !hasKwHit || x.matchesKw; });
        arr.sort(function (a, b) {
          if (a.archiveOnly !== b.archiveOnly) return a.archiveOnly ? 1 : -1;
          return b.dt.localeCompare(a.dt);
        });
        ranked[key] = arr;
      }

      var merged = [];
      var cursor = Object.create(null);
      var advanced = true;
      while (merged.length < 60 && advanced) {
        advanced = false;
        for (var oi = 0; oi < order.length && merged.length < 60; oi++) {
          var k = order[oi];
          var pos = cursor[k] || 0;
          var arrK = ranked[k] || [];
          if (pos < arrK.length) {
            merged.push(arrK[pos]);
            cursor[k] = pos + 1;
            advanced = true;
          }
        }
      }

      var out = [];
      for (var m = 0; m < merged.length; m++) {
        var primary = merged[m];
        var backups = [];
        for (var bj = 0; bj < merged.length && backups.length < 3; bj++) {
          if (bj === m) continue;
          if (merged[bj].url !== primary.url && !merged[bj].archiveOnly) {
            backups.push({ url: merged[bj].url, pwd: merged[bj].pwd, label: merged[bj].title });
          }
        }
        out.push({
          vod_id: packPanId({ title: primary.title, url: primary.url, pwd: primary.pwd, backups: backups }),
          vod_name: primary.title,
          vod_pic: '',
          vod_remarks: cloudProviderLabel(primary.url)
        });
      }
      return { list: out };
    };
    __drpy.detail = renderPackedShareDetail;
    __drpy.play = playMmShareOnly;
  }

  function installDiskSearchApi() {
    var apiUrl = asText(cfg.ext.searchUrl || cfg.ext.api || cfg.searchUrl || (cfg.origin + '/v1/search/disk'));
    var origin = asText(cfg.origin).replace(/\/+$/, '');
    var referer = asText(cfg.referer || (origin + '/'));
    var suffix = asText(cfg.bodySuffix || '');
    var isBaidu = cfg.adapter === 'bpanso-v1';

    __drpy.home = function () { return { class: [{ type_id: '1', type_name: '网盘搜索' }] }; };
    __drpy.homeVod = function () { return { list: [] }; };
    __drpy.category = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { list: [] };
      var page = Math.max(1, parseInt(pg, 10) || 1);
      var payload = suffix.charAt(0) === '"'
        ? ('{"page":' + page + ',"q":' + JSON.stringify(kw) + suffix.slice(1))
        : JSON.stringify({
            page: page,
            q: kw,
            user: '',
            exact: false,
            format: [],
            share_time: '',
            size: 15,
            type: isBaidu ? 'BDY' : 'QUARK',
            exclude_user: [],
            adv_params: { wechat_pwd: '' }
          });
      var res = requestText(apiUrl, {
        method: 'POST',
        headers: {
          'User-Agent': DEFAULT_UA,
          'Content-Type': 'application/json',
          Origin: origin,
          Referer: referer
        },
        body: payload,
        timeout: 8000
      });
      var doc = decodeJson(res.body);
      var rows = (doc && doc.data && (doc.data.list || doc.data.datas)) || (doc && (doc.datas || doc.list)) || [];
      if (!Array.isArray(rows)) return { list: [] };

      var items = [];
      for (var i = 0; i < rows.length; i++) {
        var row = rows[i];
        if (!isPlainObject(row)) continue;
        var link = asText(row.link || row.url).trim();
        if (!link && asText(row.disk_id).trim()) {
          var did = asText(row.disk_id).trim();
          var dtype = asText(row.disk_type || '').toUpperCase();
          link = (dtype === 'BDY' || isBaidu)
            ? ('https://pan.baidu.com/s/' + (did.indexOf('1') === 0 ? did : ('1' + did)))
            : ('https://pan.quark.cn/s/' + did);
        }
        if (!isSupportedCloud(link)) continue;
        var rawName = cleanText(row.disk_name || row.title || row.name);
        var title = !rawName
          ? kw
          : (rawName.toLowerCase().indexOf(kw.toLowerCase()) >= 0 ? rawName : (kw + ' [' + rawName + ']'));
        var filesJoined = asText(row.files || '') + ' ' + rawName;
        var archiveOnly = (/(?:^|\s)zip\s*\n/i.test(asText(row.files || '')) || ARCHIVE_EXT_RE.test(filesJoined)) &&
          !MEDIA_EXT_RE.test(filesJoined);
        items.push({
          title: title,
          url: link,
          pwd: asText(row.disk_pass || row.pwd || row.password || '').trim(),
          rem: cleanText(row.shared_time || row.up_time || '') || cloudProviderLabel(link),
          archiveOnly: archiveOnly,
          order: i
        });
      }
      items.sort(function (a, b) {
        if (a.archiveOnly !== b.archiveOnly) return a.archiveOnly ? 1 : -1;
        return a.order - b.order;
      });

      var out = [];
      for (var idx = 0; idx < items.length; idx++) {
        var cur = items[idx];
        var backups = [];
        for (var j = 0; j < items.length && backups.length < 3; j++) {
          if (j !== idx && items[j].url !== cur.url) {
            backups.push({ url: items[j].url, pwd: items[j].pwd, label: items[j].title });
          }
        }
        out.push({
          vod_id: packPanId({ title: cur.title, url: cur.url, pwd: cur.pwd, backups: backups }),
          vod_name: cur.title,
          vod_pic: '',
          vod_remarks: cur.rem
        });
      }
      return { list: out };
    };
    __drpy.detail = renderPackedShareDetail;
    __drpy.play = playMmShareOnly;
  }

  function installMirrorMacCmsPan() {
    var mirrors = [];
    function registerMirror(raw) {
      var s = asText(raw).trim().replace(/\/+$/, '');
      if (!/^https?:\/\/[^/?#@]+$/i.test(s)) {
        try { s = resolveEndpoint(s).origin; } catch (_) { return; }
      }
      if (s && mirrors.indexOf(s) < 0) mirrors.push(s);
    }
    if (cfg.ext.host || cfg.ext.siteUrl) registerMirror(cfg.ext.host || cfg.ext.siteUrl);
    if (cfg.extText && /^https?:\/\//i.test(cfg.extText)) {
      cfg.extText.split(/[|,;\s]+/).forEach(registerMirror);
    }
    if (Array.isArray(cfg.sites)) cfg.sites.forEach(registerMirror);
    registerMirror(cfg.origin);

    var detailPath = asText(cfg.detailPath || 'index.php/vod/detail/id/').replace(/^\/+/, '');
    var selectedMirror = '';

    function pickMirror() {
      if (selectedMirror) return selectedMirror;
      var maxProbe = Math.min(mirrors.length, 4);
      for (var i = 0; i < maxProbe; i++) {
        try {
          var res = requestText(mirrors[i] + '/', { headers: { 'User-Agent': DEFAULT_UA, Referer: mirrors[i] + '/' }, timeout: 5000 });
          if (res.body && res.body.length > 200) {
            selectedMirror = mirrors[i];
            return selectedMirror;
          }
        } catch (_) {}
      }
      selectedMirror = mirrors[0];
      return selectedMirror;
    }

    function toDetailHref(rawHref) {
      var h = asText(rawHref).trim();
      if (!h) return '';
      var mPlay = /^(https?:\/\/[^/?#]+)?(\/index\.php)?\/vod\/play\/id\/(\d+)\b[^"'?#]*/i.exec(h);
      if (mPlay) return (mPlay[1] || '') + (mPlay[2] || '/index.php') + '/vod/detail/id/' + mPlay[3] + '.html';
      var mShort = /^(https?:\/\/[^/?#]+)?(\/index\.php)?\/vodplay\/(\d+)-\d+-\d+\.html\b/i.exec(h);
      if (mShort) return (mShort[1] || '') + (mShort[2] || '') + '/voddetail/' + mShort[3] + '.html';
      return h;
    }

    function parseModuleGrid(html, site) {
      var cards = pdfa(html, 'div.module-items a.module-poster-item');
      if (!cards.length) cards = pdfa(html, 'div.module-item');
      var out = [];
      for (var i = 0; i < cards.length; i++) {
        var c = cards[i];
        var href = pdfh(c, 'a[href*="/vod/detail/"]&&href') || pdfh(c, 'a[href*="/voddetail/"]&&href') || pdfh(c, 'a&&href');
        if (!href && /^\s*<a\b/i.test(c)) {
          var hm = /\bhref=["']([^"']+)["']/i.exec(c);
          if (hm) href = hm[1];
        }
        href = toDetailHref(href);
        var title = cleanText(pdfh(c, '.module-poster-item-title&&Text') || pdfh(c, '.module-item-title&&Text') || pdfh(c, 'img&&alt') || pdfh(c, 'a&&title'))
          .replace(/^(?:立刻播放|立即播放)\s*/, '').trim();
        if (!href || !title) continue;
        out.push({
          vod_id: packPanId({ site: site, href: href }),
          vod_name: title,
          vod_pic: sanitizePoster(pdfh(c, 'img&&data-original') || pdfh(c, 'img&&data-src') || pdfh(c, 'img&&src'), site + '/'),
          vod_remarks: cleanText(pdfh(c, '.module-item-note&&Text') || pdfh(c, '.module-item-caption&&Text'))
        });
      }
      return out;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '剧集' },
          { type_id: '3', type_name: '综艺' },
          { type_id: '4', type_name: '动漫' }
        ]
      };
    };
    __drpy.homeVod = function () {
      var site = pickMirror();
      var html = requestText(site + '/', { headers: { 'User-Agent': DEFAULT_UA, Referer: site + '/' }, timeout: 6000 }).body;
      return { list: parseModuleGrid(html, site) };
    };
    __drpy.category = function (tid, pg) {
      var site = pickMirror();
      var page = Math.max(1, parseInt(pg, 10) || 1);
      var url = site + '/index.php/vod/show/id/' + encodeURIComponent(asText(tid)) + '/page/' + page + '.html';
      var html = requestText(url, { headers: { 'User-Agent': DEFAULT_UA, Referer: site + '/' }, timeout: 6000 }).body;
      var list = parseModuleGrid(html, site);
      return { page: page, pagecount: list.length ? page + 1 : page, limit: list.length, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { list: [] };
      var page = Math.max(1, parseInt(pg, 10) || 1);
      var tries = Math.min(mirrors.length, 3);
      for (var s = 0; s < tries; s++) {
        var site = mirrors[s];
        try {
          var searchUrl = page === 1
            ? (site + '/index.php/vod/search.html?wd=' + encodeURIComponent(kw))
            : (site + '/index.php/vod/search/page/' + page + '/wd/' + encodeURIComponent(kw) + '.html');
          var html = requestText(searchUrl, { headers: { 'User-Agent': DEFAULT_UA, Referer: site + '/' }, timeout: 6000 }).body;
          var nodes = pdfa(html, 'div.module-search-item');
          if (!nodes.length) nodes = pdfa(html, 'div.module-card-item');
          var out = [];
          for (var i = 0; i < nodes.length; i++) {
            var it = nodes[i];
            var href = toDetailHref(
              pdfh(it, 'a[href*="/vod/detail/"]&&href') ||
              pdfh(it, 'a[href*="/voddetail/"]&&href') ||
              pdfh(it, 'h3 a&&href') ||
              pdfh(it, 'a.module-card-item-poster&&href') ||
              pdfh(it, 'a.video-serial&&href') ||
              pdfh(it, 'a&&href')
            );
            var title = cleanText(pdfh(it, 'h3 a&&Text') || pdfh(it, '.module-card-item-title a&&Text') || pdfh(it, 'img&&alt') || pdfh(it, 'a&&title'))
              .replace(/^(?:立刻播放|立即播放)\s*/, '').trim();
            if (!href || !title) continue;
            out.push({
              vod_id: packPanId({ site: site, href: href }),
              vod_name: title,
              vod_pic: sanitizePoster(pdfh(it, 'img&&data-src') || pdfh(it, 'img&&data-original') || pdfh(it, 'img&&src'), site + '/'),
              vod_remarks: cleanText(pdfh(it, 'a.video-serial&&Text') || pdfh(it, '.module-item-note&&Text'))
            });
          }
          if (out.length) {
            selectedMirror = site;
            return { list: out };
          }
        } catch (_) {}
      }
      return { list: [] };
    };
    __drpy.detail = function (id) {
      var info = unpackPanId(id);
      var site = asText(info.site || '') || pickMirror();
      var href = asText(info.href || info.url || id);
      href = /^\d+$/.test(href) ? ('/' + detailPath + href + '.html') : toDetailHref(href);
      var html = requestText(resolveEndpoint(href, site + '/').url, { headers: { 'User-Agent': DEFAULT_UA, Referer: site + '/' }, timeout: 7000 }).body;

      var shares = [];
      var dedup = Object.create(null);
      var clipNodes = pdfa(html, '[data-clipboard-text]');
      for (var i = 0; i < clipNodes.length; i++) {
        var cm = /\bdata-clipboard-text=["']([^"']+)["']/i.exec(clipNodes[i]);
        if (cm && isCloudLink(cm[1])) collectShare(shares, dedup, cm[1], '', cleanText(clipNodes[i]));
      }
      var downLinks = pdfa(html, 'div.module-row-info a, div.module-downlist a, #download-list a');
      for (var j = 0; j < downLinks.length; j++) {
        var lk = pdfh(downLinks[j], 'a&&href');
        var lb = cleanText(pdfh(downLinks[j], 'a&&title') || pdfh(downLinks[j], 'a&&Text'));
        if (isCloudLink(lk)) collectShare(shares, dedup, lk, '', lb);
      }
      scanInlineCloudLinks(html, shares, dedup);

      var tabs = buildShareTabs(shares);
      var froms = tabs.froms.slice();
      var urls = tabs.urls.slice();

      var tabNodes = pdfa(html, '.module-tab-item span, .module-tab-item');
      var listNodes = pdfa(html, '.module-play-list');
      for (var t = 0; t < listNodes.length; t++) {
        var tabName = cleanText(t < tabNodes.length ? pdfh(tabNodes[t], 'Text') : ('线路' + (t + 1))) || ('线路' + (t + 1));
        var anchors = pdfa(listNodes[t], 'a');
        var eps = [];
        for (var e = 0; e < anchors.length; e++) {
          var epHref = pdfh(anchors[e], 'a&&href');
          var epName = cleanText(pdfh(anchors[e], 'a&&Text')) || ('第' + (e + 1) + '集');
          if (!epHref || /^(?:magnet:|ed2k:|thunder:)/i.test(epHref)) continue;
          eps.push(epName.replace(/[$#]/g, ' ') + '$' + packPanId({ site: site, playHref: epHref }));
        }
        if (eps.length) {
          froms.push(tabName);
          urls.push(eps.join('#'));
        }
      }

      return {
        list: [{
          vod_id: asText(id),
          vod_name: cleanText(pdfh(html, 'h1&&Text') || pdfh(html, '.page-title&&Text')) || asText(id),
          vod_pic: sanitizePoster(pdfh(html, '.module-item-pic img&&data-src') || pdfh(html, '.module-item-pic img&&src'), site + '/'),
          vod_content: cleanText(pdfh(html, '.video-info-content&&Html') || pdfh(html, '.zkjj_a&&Html')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id);
      if (raw.indexOf('mmshare://') === 0) return { parse: 0, url: raw };
      var info = unpackPanId(raw);
      if (info && info.playHref) {
        var site = asText(info.site || '') || pickMirror();
        var pageUrl = resolveEndpoint(info.playHref, site + '/').url;
        var html = requestText(pageUrl, { headers: { 'User-Agent': DEFAULT_UA, Referer: site + '/' }, timeout: 7000 }).body;
        var m = /var\s+player_(?:aaaa|data)\s*=\s*(\{[\s\S]*?\})\s*</i.exec(html);
        if (m) {
          var pj = decodeJson(m[1]);
          if (isPlainObject(pj) && pj.url) {
            var streamUrl = asText(pj.url);
            if (Number(pj.encrypt) === 1) streamUrl = unescape(streamUrl);
            else if (Number(pj.encrypt) === 2) streamUrl = unescape(b64DecodeUtf8(streamUrl));
            if (/^https?:\/\/[^?#]+\.(?:m3u8|mp4|flv)(?:[?#]|$)/i.test(streamUrl)) {
              return { parse: 0, url: resolveEndpoint(streamUrl).url, header: { 'User-Agent': DEFAULT_UA, Referer: site + '/' } };
            }
          }
        }
      }
      abort('drpy_media_unresolved');
    };
  }

  var registry = {
    'seedhub-v1': installSeedhub,
    'szps-v1': installPansouJson,
    'ypanso-v1': installDiskSearchApi,
    'bpanso-v1': installDiskSearchApi,
    'kkss-v1': installMirrorMacCmsPan,
    'uuss-v1': installMirrorMacCmsPan
  };
  var installer = registry[cfg.adapter];
  if (!installer) abort('drpy_source_unavailable');
  installer();
}

module.exports = function ftyPanRule(config) {
  if (!config || !SUPPORTED_PAN_ADAPTERS.includes(config.adapter) || !/^https?:\/\//.test(config.origin)) {
    throw Error('endpoint configuration required');
  }
  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule={title:' + JSON.stringify(config.adapter) + ',host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:15000,预处理:"js:rule._install();",_install:' + installPanRuntime.toString() + '};';
};
