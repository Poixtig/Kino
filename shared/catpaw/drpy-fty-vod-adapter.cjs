// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const SUPPORTED_VOD_ADAPTERS = Object.freeze([
  'jpys-v1', 'jpj-v1', 'nmyswv-v1', 'hmys-v1', 'app99-v1', 'appsx-v1', 'newcz-v1', 'libvio-v1', 'ygp-v1', 'jumitv-v1'
]);

function installVodRuntime() {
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
  function detectChallenge(body, status) {
    var text = asText(body);
    if (!text) return false;
    if (/(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|<title>\s*Just a moment\.\.\.\s*<\/title>|Attention Required!\s*\|\s*Cloudflare|Checking your browser|正在验证您的浏览器|系统安全验证|verify you are human|请完成滑块验证|verifySlider|验证码不正确)/i.test(text)) {
      return true;
    }
    var statusNum = Number(status) || 0;
    var isBlocked = statusNum === 401 || statusNum === 403 || statusNum === 429 || statusNum === 503;
    var hasKnownMarkup = /(?:\/voddetail\/|\/vodplay\/|\/vod\/detail\/|module-item|vod-item|vodlist|myui-vodlist|stui-vodlist|video-info|"vod_id"\s*:|"vodId"\s*:)/i.test(text);
    if (!isBlocked && (text.length >= 24000 || hasKnownMarkup)) return false;
    return /(?:challenges\.cloudflare\.com|cf-turnstile|人机验证)/i.test(text) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(text);
  }
  function assertNoChallenge(body, status) {
    if (detectChallenge(body, status)) abort('drpy_verification_required');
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
    if (!cand || /(?:sogoucdn\.com|imagehub\.cc)/i.test(cand)) return '';
    if (cand.indexOf('//') === 0) cand = 'https:' + cand;
    try {
      var resolved = joinUrl(baseUrl || (cfg.origin + '/'), cand);
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(resolved) && !/[\x00-\x20\x7f\\]/.test(resolved) ? resolved : '';
    } catch (_) {
      return '';
    }
  }
  function utf8ToB64(input) {
    return CryptoJS.enc.Base64.stringify(CryptoJS.enc.Utf8.parse(asText(input)));
  }
  function b64ToUtf8(encoded) {
    var norm = asText(encoded).trim().replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    return CryptoJS.enc.Base64.parse(norm).toString(CryptoJS.enc.Utf8);
  }
  function aesCbcDecrypt(cipherB64, keyStr, ivStr) {
    var algo = keyStr.length > 16 ? 'aes-256-cbc' : 'aes-128-cbc';
    var out = nodeCipher('decrypt', algo, utf8ToB64(keyStr), utf8ToB64(ivStr), cipherB64, '');
    return b64ToUtf8(out.data);
  }
  function aesCbcEncrypt(plainText, keyStr, ivStr) {
    var algo = keyStr.length > 16 ? 'aes-256-cbc' : 'aes-128-cbc';
    return nodeCipher('encrypt', algo, utf8ToB64(keyStr), utf8ToB64(ivStr), utf8ToB64(plainText), '').data;
  }
  function randomHex(length) {
    var buf = new Uint8Array(Math.ceil(length / 2));
    crypto.getRandomValues(buf);
    var hex = '';
    for (var i = 0; i < buf.length; i++) hex += ('0' + buf[i].toString(16)).slice(-2);
    return hex.slice(0, length);
  }
  function generateUuid() {
    var h = randomHex(32);
    return h.slice(0, 8) + '-' + h.slice(8, 12) + '-4' + h.slice(13, 16) + '-a' + h.slice(17, 20) + '-' + h.slice(20, 32);
  }
  function requestHttp(url, options) {
    var res;
    try { res = req(url, Object.assign({ timeout: 10000 }, options || {})); }
    catch (err) { abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable'); }
    if (!res || typeof res.content !== 'string') abort('drpy_source_unavailable');
    assertNoChallenge(res.content, res.code);
    return res;
  }
  function requestSoft(url, options) {
    try {
      var res = req(url, Object.assign({ timeout: 4500 }, options || {}));
      if (!res || typeof res.content !== 'string') return { ok: false, code: 0, content: '' };
      if (detectChallenge(res.content, res.code)) {
        return { ok: false, code: 403, challenge: true, content: res.content };
      }
      return { ok: res.code >= 200 && res.code < 400, code: res.code, content: res.content, headers: res.headers };
    } catch (_) {
      return { ok: false, code: 0, content: '' };
    }
  }
  function isDirectMedia(url) {
    return /\.(?:m3u8|mp4|flv|mpd|mkv|ts|mp3|m4a)(?:[?#]|$)/i.test(asText(url));
  }
  function isCloudShare(url) {
    return /(?:pan\.quark\.cn|drive\.uc\.cn|pan\.baidu\.com|aliyundrive\.com|alipan\.com|cloud\.189\.cn|115\.com|115cdn\.com|123pan\.com|123684\.com|123865\.com|123912\.com|caiyun\.139\.com)/i.test(asText(url));
  }
  function pickHostFromExtOrDefault(fallback) {
    var ext = asText(cfg.extText);
    var base = /^https?:\/\/[^\s|,;]+/i.test(ext) ? ext.split(/[|,;\s]+/)[0] : asText(fallback);
    return base.replace(/\/+$/, '');
  }

  function installJpys() {
    var host = pickHostFromExtOrDefault(cfg.defaultHost);
    var deviceId = generateUuid();

    function apiGet(pathAndQuery, signInput) {
      var ts = String(Date.now());
      var raw = signInput ? (signInput + cfg.signSuffix + ts) : (cfg.signSuffix.replace(/^&/, '') + ts);
      var sign = CryptoJS.SHA1(CryptoJS.MD5(raw).toString()).toString();
      var res = requestHttp(host + pathAndQuery, {
        headers: { 'User-Agent': cfg.userAgent, deviceid: deviceId, t: ts, sign: sign, Accept: 'application/json,*/*' }
      });
      if (res.code < 200 || res.code >= 300) abort();
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      return isPlainObject(doc) ? (doc.data !== undefined ? doc.data : doc) : {};
    }
    function mapCard(it) {
      if (!isPlainObject(it)) return null;
      var id = asText(it.vodId || it.id).trim();
      var name = asText(it.vodName || it.title).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vodPic || it.pic, host + '/'),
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
      var data = apiGet('/api/mw-movie/anonymous/home/hotSearch', '');
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []);
      return { list: rows.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = extend || {};
      var area = asText(ext.area).trim();
      var year = asText(ext.year).trim();
      var qs = 'area=' + encodeURIComponent(area) + '&pageNum=' + page + '&type1=' + encodeURIComponent(asText(tid)) + '&year=' + encodeURIComponent(year);
      var signQs = 'area=' + area + '&pageNum=' + page + '&type1=' + asText(tid) + '&year=' + year;
      var data = apiGet('/api/mw-movie/anonymous/video/list?' + qs, signQs);
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 15, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 8, total: 0, list: [] };
      var path = '/api/mw-movie/anonymous/video/searchByWord?keyword=' + encodeURIComponent(kw) + '&pageNum=' + page + '&pageSize=12';
      var data = apiGet(path, 'keyword=' + kw + '&pageNum=' + page + '&pageSize=12');
      var rows = isPlainObject(data) && isPlainObject(data.result) && Array.isArray(data.result.list)
        ? data.result.list
        : (isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []));
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 12, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var vid = asText(id).trim();
      var data = apiGet('/api/mw-movie/anonymous/video/detail?id=' + encodeURIComponent(vid), 'id=' + vid);
      if (!isPlainObject(data)) abort('drpy_source_response');
      var eps = [];
      (Array.isArray(data.episodeList) ? data.episodeList : []).forEach(function (ep, idx) {
        if (!isPlainObject(ep)) return;
        var nid = asText(ep.nid || ep.id).trim();
        if (!nid) return;
        var epName = asText(ep.name || ('第' + (idx + 1) + '集')).replace(/[$#]/g, ' ').trim();
        eps.push(epName + '$' + vid + '@@@' + nid);
      });
      return {
        list: [{
          vod_id: vid,
          vod_name: asText(data.vodName || vid).trim(),
          vod_pic: sanitizePoster(data.vodPic, host + '/'),
          type_name: asText(data.vodClass).trim(),
          vod_year: asText(data.vodYear).trim(),
          vod_area: asText(data.vodArea).trim(),
          vod_remarks: asText(data.vodRemarks || data.vodVersion).trim(),
          vod_actor: asText(data.vodActor).trim(),
          vod_director: asText(data.vodDirector).trim(),
          vod_content: cleanText(data.vodContent || data.vodBlurb),
          vod_play_from: eps.length ? '金牌线路' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var parts = asText(id).split('@@@');
      if (parts.length >= 2) {
        var q = 'clientType=3&id=' + parts[0] + '&nid=' + parts[1];
        var data = apiGet('/api/mw-movie/anonymous/v2/video/episode/url?' + q, q);
        var list = isPlainObject(data) && Array.isArray(data.list) ? data.list : [];
        var streamUrl = list.length ? asText(list[0].url).trim() : asText(data.url || data.playUrl).trim();
        if (!streamUrl) abort('drpy_media_unresolved');
        return { parse: 0, url: resolveEndpoint(streamUrl, host + '/').url, header: { 'User-Agent': cfg.userAgent, Referer: host + '/' } };
      }
      return { parse: 0, url: resolveEndpoint(id, host + '/').url, header: { 'User-Agent': cfg.userAgent } };
    };
  }

  function installJpj() {
    var host = asText(cfg.defaultHost).replace(/\/+$/, '');
    var imgDomain = '';
    var resolved = false;

    function ensureHost() {
      if (resolved) return;
      resolved = true;
      var candidates = [];
      if (asText(cfg.extText) && /^https?:\/\//i.test(asText(cfg.extText))) {
        asText(cfg.extText).split(/[|,;\s]+/).forEach(function (u) {
          if (/^https?:\/\//i.test(u)) candidates.push(u.replace(/\/+$/, ''));
        });
      }
      try {
        var dnsRes = req(cfg.alidnsUrl, { timeout: 2200, headers: { Accept: 'application/json' } });
        if (dnsRes && dnsRes.code === 200 && typeof dnsRes.content === 'string') {
          var dnsDoc = JSON.parse(dnsRes.content);
          if (dnsDoc && Array.isArray(dnsDoc.Answer)) {
            dnsDoc.Answer.forEach(function (ans) {
              asText(ans && ans.data).replace(/["\\\s]/g, '').split(',').forEach(function (dom) {
                if (dom && /^[a-z0-9.-]+$/i.test(dom)) candidates.push(cfg.fanPrefix + dom);
              });
            });
          }
        }
      } catch (_) {}
      candidates.push(host);
      var maxProbe = Math.min(candidates.length, 3);
      for (var i = 0; i < maxProbe; i++) {
        var cand = candidates[i].replace(/\/+$/, '');
        try {
          var res = req(cand + cfg.domainConfigPath, { timeout: 2200, headers: { 'User-Agent': cfg.userAgent } });
          if (res && res.code >= 200 && res.code < 300 && typeof res.content === 'string') {
            host = cand;
            try {
              var conf = JSON.parse(res.content);
              if (conf && conf.data && conf.data.imgDomain) {
                var dom = asText(conf.data.imgDomain).split(',')[0].trim();
                if (dom) imgDomain = /^https?:\/\//i.test(dom) ? dom.replace(/\/+$/, '') : ('https://' + dom.replace(/\/+$/, ''));
              }
            } catch (_) {}
            break;
          }
        } catch (_) {}
      }
    }
    function buildPoster(raw) {
      var s = asText(raw).trim();
      if (!s) return '';
      if (/^https?:\/\//i.test(s)) return sanitizePoster(s);
      if (imgDomain) return sanitizePoster(imgDomain + (s.charAt(0) === '/' ? s : '/' + s));
      return sanitizePoster(s, host + '/');
    }
    function apiGet(path) {
      ensureHost();
      var res = requestHttp(host + path, { headers: { 'User-Agent': cfg.userAgent, Accept: 'application/json,*/*' } });
      if (res.code < 200 || res.code >= 300) abort();
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      return isPlainObject(doc) ? doc.data : null;
    }
    function mapCard(it) {
      if (!isPlainObject(it)) return null;
      var id = asText(it.id || it.vod_id).trim();
      var name = asText(it.title || it.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: buildPoster(it.path || it.thumbnail || it.cover_image || it.vod_pic),
        vod_remarks: asText(it.mask || (it.playlist && it.playlist.title) || it.score || '').trim()
      };
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '电视剧' },
          { type_id: '3', type_name: '动漫' },
          { type_id: '4', type_name: '综艺' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () {
      var data = apiGet('/api/slide/list?pos_id=88');
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []);
      return { list: rows.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = extend || {};
      var path = '/api/crumb/list?fcate_pid=' + encodeURIComponent(asText(tid)) +
        '&area=' + encodeURIComponent(asText(ext.area || '0')) +
        '&year=' + encodeURIComponent(asText(ext.year || '0')) +
        '&type=0&sort=' + encodeURIComponent(asText(ext.by || 'hot')) +
        '&page=' + page + '&category_id=';
      var data = apiGet(path);
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 15 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var data = apiGet('/api/v2/search/videoV2?key=' + encodeURIComponent(kw) + '&category_id=88&page=' + page + '&pageSize=20');
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.data) ? data.data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []));
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var vid = asText(id).trim();
      var data = apiGet('/api/video/detailv2?id=' + encodeURIComponent(vid));
      if (!isPlainObject(data)) abort('drpy_source_response');
      var froms = [];
      var groups = [];
      (Array.isArray(data.source_list_source) ? data.source_list_source : []).forEach(function (line, idx) {
        if (!isPlainObject(line)) return;
        var name = asText(line.name || ('线路' + (idx + 1))).trim();
        if (/常规/.test(name)) name = name.replace(/常规/g, '边下边播');
        var eps = [];
        (Array.isArray(line.source_list) ? line.source_list : []).forEach(function (ep, eIdx) {
          if (!isPlainObject(ep)) return;
          var u = asText(ep.url).trim();
          if (!u || /^(?:magnet:|tvbox-xg:|jianpian:|ed2k:|thunder:)/i.test(u) || !/^https?:\/\//i.test(u)) return;
          var title = asText(ep.source_name || ep.weight || ('第' + (eIdx + 1) + '集')).replace(/[$#]/g, ' ').trim();
          eps.push(title + '$' + u);
        });
        if (eps.length) {
          froms.push(name);
          groups.push(eps.join('#'));
        }
      });
      return {
        list: [{
          vod_id: vid,
          vod_name: asText(data.title || vid).trim(),
          vod_pic: buildPoster(data.thumbnail || data.path),
          vod_year: asText(data.year).trim(),
          vod_area: asText(data.area).trim(),
          vod_remarks: asText(data.mask || data.score).trim(),
          vod_content: cleanText(data.description),
          vod_play_from: froms.join('$$$'),
          vod_play_url: groups.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(id, host + '/').url, header: { 'User-Agent': cfg.userAgent } };
    };
  }

  function installNmyswv() {
    var host = pickHostFromExtOrDefault(cfg.defaultHost);
    var mobileUa = 'Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36';

    function fetchHtml(pathOrUrl) {
      var res = requestHttp(resolveEndpoint(pathOrUrl, host + '/').url, { headers: { 'User-Agent': mobileUa, Referer: host + '/' } });
      if (res.code < 200 || res.code >= 400) abort();
      return res.content;
    }
    function parseList(html) {
      var nodes = pdfa(html, 'div.globalPicList ul li');
      if (!nodes.length) nodes = pdfa(html, 'ul.resize_list li');
      if (!nodes.length) nodes = pdfa(html, 'ul#data_list li');
      return nodes.map(function (n) {
        var href = pdfh(n, 'a&&href');
        var name = pdfh(n, 'span.sTit&&Text') || pdfh(n, 'a&&title');
        if (!href || !name) return null;
        return {
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(n, 'img&&data-src') || pdfh(n, 'img&&src'), host + '/'),
          vod_remarks: pdfh(n, 'a > div > span.sBottom > span&&Text') || pdfh(n, 'span.sDes&&Text')
        };
      }).filter(Boolean);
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
    __drpy.homeVod = function () { return { list: parseList(fetchHtml(host + '/')) }; };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var ext = extend || {};
      var path = '/index.php?m=vod-list-id-' + encodeURIComponent(asText(tid)) +
        '-pg-' + page + '-order--by-' + encodeURIComponent(asText(ext.by || 'time')) +
        '-class--year-' + encodeURIComponent(asText(ext.year)) +
        '-letter--area-' + encodeURIComponent(asText(ext.area)) + '-lang-.html';
      var list = parseList(fetchHtml(path));
      return { page: page, pagecount: list.length ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var res = requestHttp(host + '/index.php?m=vod-search', {
        method: 'POST',
        headers: { 'User-Agent': mobileUa, 'Content-Type': 'application/x-www-form-urlencoded', Referer: host + '/' },
        body: 'wd=' + encodeURIComponent(kw)
      });
      var list = parseList(res.content);
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var html = fetchHtml(id);
      var tabs = pdfa(html, 'div.numTab a');
      var boxes = pdfa(html, 'div.numList ul');
      if (!boxes.length) boxes = pdfa(html, 'ul.list_tab_img');
      var froms = [];
      var groups = [];
      boxes.forEach(function (box, idx) {
        var tabName = tabs[idx] ? pdfh(tabs[idx], 'a&&Text') : ('线路' + (idx + 1));
        var eps = pdfa(box, 'a').map(function (a) {
          var h = pdfh(a, 'a&&href');
          var t = pdfh(a, 'a&&Text');
          return (h && t) ? (t.replace(/[$#]/g, ' ').trim() + '$' + h) : '';
        }).filter(Boolean);
        if (eps.length) {
          froms.push(tabName || ('线路' + (idx + 1)));
          groups.push(eps.join('#'));
        }
      });
      return {
        list: [{
          vod_id: asText(id),
          vod_name: pdfh(html, 'h1&&Text') || pdfh(html, 'div.pagehd h1&&Text') || asText(id),
          vod_pic: sanitizePoster(pdfh(html, 'div.posterPic img&&src') || pdfh(html, 'img.lazy&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'div.introTxt&&Html') || pdfh(html, 'p.txtDesc&&Html')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: groups.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var playHdr = { 'User-Agent': mobileUa, Referer: host + '/' };
      if (isDirectMedia(id)) return { parse: 0, url: resolveEndpoint(id, host + '/').url, header: playHdr };
      var html = fetchHtml(id);
      var srcIdx = (/vod-play-id-\d+-src-(\d+)-num-\d+/.exec(asText(id)) || [0, '1'])[1];
      var numIdx = (/vod-play-id-\d+-src-\d+-num-(\d+)/.exec(asText(id)) || [0, '1'])[1];
      var macMatch = /mac_url\s*=\s*['"]([^'"]+)['"]/.exec(html);
      if (macMatch && macMatch[1]) {
        var lines = macMatch[1].split('$$$');
        var line = lines[Math.max(0, Number(srcIdx) - 1)] || lines[0] || '';
        var eps = line.split('#');
        var ep = eps[Math.max(0, Number(numIdx) - 1)] || eps[0] || '';
        var target = ep.indexOf('$') >= 0 ? ep.split('$')[1] : ep;
        if (target && isDirectMedia(target)) {
          return { parse: 0, url: resolveEndpoint(target, host + '/').url, header: playHdr };
        }
        if (target) {
          var iframeSrc = pdfh(html, 'iframe&&src');
          if (iframeSrc) {
            var iframeHtml = fetchHtml(iframeSrc);
            var m = /["'](https?:\/\/[^"']+\.(?:m3u8|mp4)[^"']*)["']/i.exec(iframeHtml);
            if (m && m[1]) return { parse: 0, url: resolveEndpoint(m[1]).url, header: playHdr };
          }
        }
      }
      var direct = /["'](https?:\/\/[^"']+\.(?:m3u8|mp4)[^"']*)["']/i.exec(html);
      if (direct && direct[1]) return { parse: 0, url: resolveEndpoint(direct[1]).url, header: playHdr };
      abort('drpy_media_unresolved');
    };
  }

  function installHmys() {
    var ext = isPlainObject(cfg.ext) ? cfg.ext : {};
    var initUrl = asText(ext.tokenUrl || ext.url || ext.host || cfg.defaultInitUrl).trim();
    var isV2 = /init_v2|new_public/i.test(initUrl);
    var appName = asText(ext.appName || (isV2 ? 'xingkongshipin' : cfg.appName));
    var channelCode = asText(ext.channelCode || (isV2 ? cfg.v2Channel : cfg.channelCode));
    var pkgName = asText(ext.packageName || (isV2 ? cfg.v2Pkg : cfg.packageName));
    var signKey = asText(ext.sginKey || ext.signKey || (isV2 ? cfg.v2SignKey : cfg.signKey));
    var version = isV2 ? '50100' : '43000';
    var aesKey = asText(ext.key || cfg.aesKey);
    var aesIv = asText(ext.iv || (isV2 ? cfg.aesIv2 : cfg.aesIv1));
    var deviceId = CryptoJS.MD5(randomHex(24)).toString().slice(0, 16);
    var token = '';
    var apiBase = '';
    var initialized = false;

    function decryptBody(rawText) {
      var clean = asText(rawText).trim().replace(/^"+|"+$/g, '');
      if (!clean) abort('drpy_source_response');
      if (clean.charAt(0) === '{' || clean.charAt(0) === '[') return JSON.parse(clean);
      var ivCandidates = [aesIv, cfg.aesIv1, cfg.aesIv2];
      for (var i = 0; i < ivCandidates.length; i++) {
        try {
          var dec = aesCbcDecrypt(clean, aesKey, ivCandidates[i]);
          if (dec && (dec.trim().charAt(0) === '{' || dec.trim().charAt(0) === '[')) return JSON.parse(dec.trim());
        } catch (_) {
          globalThis.__drpyUnsupported = null;
        }
      }
      abort('drpy_source_response');
    }

    function buildHeaders(paramsObj) {
      var curTime = String(Math.floor(Date.now() / 1000));
      var hdr = {
        'User-Agent': isV2 ? cfg.uaOk412 : cfg.uaOk49,
        'log-header': 'I am the log request header.',
        app_name: appName,
        channel_code: channelCode,
        cur_time: curTime,
        device_id: deviceId,
        mob_mfr: 'Xiaomi',
        mobmodel: '22041211AC',
        package_name: pkgName,
        sys_platform: 'android',
        sysrelease: '12',
        version: version
      };
      if (token) hdr.token = token;
      var signObj = Object.assign({}, paramsObj || {}, {
        app_name: appName,
        channel_code: channelCode,
        cur_time: curTime,
        device_id: deviceId,
        package_name: pkgName,
        sys_platform: 'android',
        version: version
      });
      if (token) signObj.token = token;
      var parts = [];
      Object.keys(signObj).sort().forEach(function (k) {
        var v = asText(signObj[k]);
        if (v !== '') parts.push(k + '=' + v);
      });
      hdr.sign = CryptoJS.MD5(parts.join('&') + '&key=' + signKey).toString();
      return hdr;
    }

    function apiCall(urlOrPath, params) {
      var base = /^https?:\/\//i.test(urlOrPath) ? urlOrPath : (apiBase + urlOrPath);
      var p = params || {};
      var qs = [];
      Object.keys(p).forEach(function (k) {
        if (p[k] !== undefined && p[k] !== null && asText(p[k]) !== '') {
          qs.push(encodeURIComponent(k) + '=' + encodeURIComponent(asText(p[k])));
        }
      });
      var fullUrl = qs.length ? (base + (base.indexOf('?') >= 0 ? '&' : '?') + qs.join('&')) : base;
      var res = requestHttp(fullUrl, { headers: buildHeaders(p) });
      if (res.code < 200 || res.code >= 300) abort();
      var doc = decryptBody(res.content);
      return isPlainObject(doc) && isPlainObject(doc.data) ? doc.data : doc;
    }

    function ensureInit() {
      if (initialized) return;
      initialized = true;
      if (asText(ext.api) && /^https?:\/\//i.test(asText(ext.api))) {
        apiBase = asText(ext.api).replace(/\/+$/, '');
      }
      try {
        var d = apiCall(initUrl, {});
        if (isPlainObject(d)) {
          if (d.token) token = asText(d.token);
          else if (isPlainObject(d.user_info) && d.user_info.token) token = asText(d.user_info.token);
          var cand = asText(d.api_url || (Array.isArray(d.api_url_list) ? d.api_url_list[0] : '')).trim();
          if (cand && /^https?:\/\//i.test(cand)) apiBase = cand.replace(/\/+$/, '');
        }
      } catch (_) {
        globalThis.__drpyUnsupported = null;
      }
      if (!apiBase) apiBase = resolveEndpoint(initUrl).origin;
    }

    function signCdnUrl(mediaUrl, ckStr, sKey) {
      var clean = asText(mediaUrl).split('?')[0];
      var m = /^https?:\/\/[^/?#]+(\/[^?#]*)/.exec(clean);
      var pathname = m ? m[1] : '/';
      var key = asText(sKey).trim() || signKey;
      var hexTime = Math.floor(Date.now() / 1000).toString(16);
      var wsSecret = CryptoJS.MD5(key + pathname + hexTime).toString();
      var ck = asText(ckStr).trim();
      if (ck && ck.indexOf('Time=') < 0 && ck.indexOf('k=') !== 0 && ck.indexOf('az=') !== 0) {
        try { ck = b64ToUtf8(ck).trim(); } catch (_) {}
      }
      return clean + '?' + (ck ? (ck + '&') : '') + 'wsSecret=' + wsSecret + '&wsTime=' + hexTime;
    }

    function mapCard(it) {
      if (!isPlainObject(it)) return null;
      var info = isPlainObject(it.vod_info) ? it.vod_info : it;
      var id = asText(info.id || info.vod_id).trim();
      var name = asText(info.vod_name || info.title).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(info.vod_pic || info.pic),
        vod_remarks: asText(info.vod_remarks || info.collection_new_title || info.vod_serial || info.vod_total).trim()
      };
    }

    __drpy.home = function () {
      ensureInit();
      var path = asText(ext.typePath || (isV2 ? '/api/new_type/list_v2' : '/api/type/get_list'));
      var data = apiCall(path, {});
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []);
      var classes = [];
      rows.forEach(function (c) {
        if (!isPlainObject(c)) return;
        var tid = asText(c.id || c.type_id).trim();
        var tname = asText(c.type_name || c.name).replace(/[\uD800-\uDBFF][\uDC00-\uDFFF]/g, '').trim();
        if (tid && tname && !/推荐|精选/.test(tname)) classes.push({ type_id: tid, type_name: tname });
      });
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      ensureInit();
      var path = asText(ext.channelPath || (isV2 ? '/api/new_channel/get_info_v2' : '/api/channel/get_info'));
      var data = apiCall(path, { id: '1' });
      var out = [];
      var seen = Object.create(null);
      var blocks = isPlainObject(data) && Array.isArray(data.vod_list) ? data.vod_list : (Array.isArray(data) ? data : []);
      blocks.forEach(function (b) {
        var sub = isPlainObject(b) && Array.isArray(b.list) ? b.list : [b];
        sub.forEach(function (it) {
          var card = mapCard(it);
          if (card && !seen[card.vod_id]) {
            seen[card.vod_id] = true;
            out.push(card);
          }
        });
      });
      return { list: out };
    };
    __drpy.category = function (tid, pg) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var path = asText(ext.categoryPath || (isV2 ? '/api/new_search/result_v2' : '/api/search/result'));
      var data = apiCall(path, { type_id: asText(tid), page: String(page), page_size: '18' });
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 18 ? page + 1 : page, limit: 18, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 18, total: 0, list: [] };
      var path = asText(ext.searchPath || (isV2 ? '/api/new_search/result_v2' : '/api/search/result'));
      var data = apiCall(path, { keyword: kw, word: kw, page: String(page), page_size: '18' });
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 18 ? page + 1 : page, limit: 18, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      ensureInit();
      var vid = asText(id).trim();
      var path = asText(ext.collectionPath || (isV2 ? '/api/new_video/collection_v2' : '/api/video/collection'));
      var data = apiCall(path, { id: vid, vod_id: vid });
      var info = isPlainObject(data) && isPlainObject(data.vod_info) ? data.vod_info : (isPlainObject(data) ? data : {});
      var ck = asText(data.nc_token || data.vod_token || info.nc_token || info.vod_token).trim();
      var cols = Array.isArray(data.vod_collection) ? data.vod_collection : (Array.isArray(info.vod_collection) ? info.vod_collection : []);
      var eps = [];
      cols.forEach(function (ep, idx) {
        if (!isPlainObject(ep)) return;
        var epName = asText(ep.collection_title || ep.title || ('第' + (idx + 1) + '集')).replace(/[$#]/g, ' ').trim();
        var payload = JSON.stringify({
          vod_id: vid,
          collection_id: asText(ep.id || ep.collection_id).trim(),
          vod_url: asText(ep.vod_url || ep.url).trim(),
          ck: ck
        });
        eps.push(epName + '$' + utf8ToB64(payload));
      });
      return {
        list: [{
          vod_id: vid,
          vod_name: asText(info.vod_name || info.title || vid).trim(),
          vod_pic: sanitizePoster(info.vod_pic || info.pic),
          type_name: asText(info.vod_tag || info.type_name).trim(),
          vod_year: asText(info.vod_year).trim(),
          vod_area: asText(info.vod_area).trim(),
          vod_remarks: asText(info.vod_remarks).trim(),
          vod_actor: asText(info.vod_actor).trim(),
          vod_director: asText(info.vod_director).trim(),
          vod_content: cleanText(info.vod_content),
          vod_play_from: eps.length ? '海绵专线' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      ensureInit();
      var meta = {};
      try { meta = JSON.parse(b64ToUtf8(id)); } catch (_) {}
      var vodUrl = asText(meta.vod_url).trim();
      var ck = asText(meta.ck).trim();
      if (!vodUrl && meta.collection_id) {
        var rPath = isV2 ? '/api/new_video/result_v2' : '/api/video/result';
        var rd = apiCall(rPath, { vod_id: asText(meta.vod_id), collection_id: asText(meta.collection_id) });
        if (isPlainObject(rd)) {
          vodUrl = asText(rd.vod_url || rd.url).trim();
          ck = asText(rd.nc_token || rd.vod_token || ck).trim();
        }
      }
      if (!vodUrl) abort('drpy_media_unresolved');
      if (ck && /\.m3u8(?:[?#]|$)/i.test(vodUrl)) {
        var proxyUrl = getProxy() + '&type=m3u8&url=' + encodeURIComponent(utf8ToB64(vodUrl)) + '&ck=' + encodeURIComponent(ck) + '&sign=' + encodeURIComponent(signKey);
        return { parse: 0, url: proxyUrl, header: { 'User-Agent': 'Mozi', Accept: '*/*' } };
      }
      return { parse: 0, url: resolveEndpoint(vodUrl).url, header: { 'User-Agent': 'Mozi', Accept: '*/*' } };
    };
    __drpy.proxy = function (params) {
      var p = params || {};
      var rawUrl = b64ToUtf8(asText(p.url));
      var ck = asText(p.ck);
      var sKey = asText(p.sign) || signKey;
      var signedM3u8 = signCdnUrl(rawUrl, ck, sKey);
      var res = requestHttp(signedM3u8, { headers: { 'User-Agent': 'Mozi', Accept: '*/*' } });
      if (res.code < 200 || res.code >= 300 || res.content.indexOf('#EXTM3U') < 0) abort('drpy_media_unresolved');
      var baseClean = rawUrl.split('?')[0];
      var lines = res.content.split(/\r?\n/).map(function (line) {
        var trimmed = line.trim();
        if (!trimmed || trimmed.charAt(0) === '#') return line;
        return signCdnUrl(joinUrl(baseClean, trimmed.split('?')[0]), ck, sKey);
      });
      return [200, 'application/vnd.apple.mpegurl', lines.join('\n')];
    };
  }

  function installApp99() {
    var ext = isPlainObject(cfg.ext) ? cfg.ext : {};
    var host = asText(ext.host || ext.url || cfg.origin).replace(/\/+$/, '');
    var appKey = asText(ext.appkey || ext.appKey).trim();
    var aesKey = asText(ext.key || ext.aesKey).trim();
    var aesIv = asText(ext.iv || cfg.defaultIv).trim();
    var apiVer = asText(ext.apiVersion || ext.version || '1.0.0').trim();
    var token = '';
    var parseMap = Object.create(null);
    var categories = [];
    var initialized = false;

    function apiPost(path, bodyObj) {
      var ts = String(Math.floor(Date.now() / 1000));
      var nonce = randomHex(16);
      var bodyStr = JSON.stringify(bodyObj || {});
      var encBody = aesKey ? aesCbcEncrypt(bodyStr, aesKey, aesIv) : bodyStr;
      var hdr = {
        'User-Agent': cfg.userAgent,
        'Content-Type': 'application/json',
        appkey: appKey,
        timestamp: ts,
        nonce: nonce,
        api_version: apiVer,
        sign: CryptoJS.MD5([appKey, ts, nonce, apiVer, bodyStr].join(':')).toString()
      };
      if (token) { hdr.token = token; hdr.usertoken = token; }
      var res = requestHttp(host + path, {
        method: 'POST',
        headers: hdr,
        body: aesKey ? JSON.stringify({ data: encBody }) : bodyStr
      });
      if (res.code < 200 || res.code >= 300) abort();
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      var payload = isPlainObject(doc) ? (doc.data !== undefined ? doc.data : doc) : doc;
      if (typeof payload === 'string' && aesKey && payload.trim().charAt(0) !== '{') {
        try { payload = JSON.parse(aesCbcDecrypt(payload.trim(), aesKey, aesIv)); } catch (_) {}
      }
      return payload;
    }

    function ensureInit() {
      if (initialized) return;
      initialized = true;
      try {
        var d = apiPost('/app/systemInit', {});
        if (isPlainObject(d)) {
          if (d.token) token = asText(d.token);
          if (Array.isArray(d.categories)) categories = d.categories;
          if (Array.isArray(d.parses)) {
            d.parses.forEach(function (p) {
              if (isPlainObject(p) && p.name && (p.parseUrl || p.apiUrl || p.apiurl)) {
                parseMap[asText(p.name)] = asText(p.parseUrl || p.apiUrl || p.apiurl);
              }
            });
          }
        }
      } catch (_) {
        globalThis.__drpyUnsupported = null;
      }
    }

    function mapCard(it) {
      if (!isPlainObject(it)) return null;
      var id = asText(it.vod_id || it.id).trim();
      var name = asText(it.vod_name || it.name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vod_pic, host + '/'),
        vod_remarks: asText(it.vod_remarks).trim()
      };
    }

    __drpy.home = function () {
      ensureInit();
      var classes = categories.map(function (c) {
        return isPlainObject(c) && (c.type_id || c.id) && (c.type_name || c.name)
          ? { type_id: asText(c.type_id || c.id), type_name: asText(c.type_name || c.name) }
          : null;
      }).filter(Boolean);
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      ensureInit();
      var data = apiPost('/vod/search', { page: 1, limit: 21 });
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      return { list: rows.map(mapCard).filter(Boolean) };
    };
    __drpy.category = function (tid, pg) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var data = apiPost('/vod/search', { type_id: asText(tid), page: page, limit: 21 });
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 21 ? page + 1 : page, limit: 21, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 21, total: 0, list: [] };
      var data = apiPost('/vod/search', { keyword: kw, wd: kw, page: page, limit: 21 });
      var rows = isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 21 ? page + 1 : page, limit: 21, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      ensureInit();
      var vid = asText(id).trim();
      var data = apiPost('/vod/detail', { vod_id: vid, id: vid });
      var info = isPlainObject(data) && isPlainObject(data.vod) ? data.vod : (isPlainObject(data) ? data : {});
      return {
        list: [{
          vod_id: asText(info.vod_id || vid),
          vod_name: asText(info.vod_name || vid),
          vod_pic: sanitizePoster(info.vod_pic, host + '/'),
          vod_year: asText(info.vod_year),
          vod_area: asText(info.vod_area),
          vod_remarks: asText(info.vod_remarks),
          vod_actor: asText(info.vod_actor),
          vod_director: asText(info.vod_director),
          vod_content: cleanText(info.vod_content),
          vod_play_from: asText(info.vod_play_from),
          vod_play_url: asText(info.vod_play_url)
        }]
      };
    };
    __drpy.play = function (flag, id) {
      ensureInit();
      var raw = asText(id).split('@')[0].trim();
      if (isDirectMedia(raw)) return { parse: 0, url: resolveEndpoint(raw, host + '/').url, header: { 'User-Agent': cfg.userAgent } };
      var parseUrl = parseMap[asText(flag)] || '';
      if (parseUrl && /^https?:\/\//i.test(parseUrl)) {
        var res = requestHttp(parseUrl + encodeURIComponent(raw), { headers: { 'User-Agent': cfg.userAgent } });
        var doc;
        try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_media_unresolved'); }
        var u = asText((isPlainObject(doc.data) ? doc.data.url : '') || doc.url).trim();
        if (u) return { parse: 0, url: resolveEndpoint(u).url, header: { 'User-Agent': cfg.userAgent } };
      }
      abort('drpy_media_unresolved');
    };
  }

  function installAppSx() {
    var ext = isPlainObject(cfg.ext) ? cfg.ext : {};
    var host = asText(ext.host || ext.url || '').replace(/\/+$/, '');
    var domainSpec = asText(ext.domain).trim();
    var ver = Number(ext.ver) || 119;
    var verStr = asText(ext.version || cfg.defaultVerStr);
    var aesKey = asText(ext.key).trim();
    var aesIv = asText(ext.iv || aesKey).trim();
    var useRsa = asText(ext.session) === '1';
    var ua = asText(ext.ua || (ver > 119 ? cfg.uaOk314 : cfg.uaOk310));
    var deviceId = asText(ext.device || randomHex(32));
    var token = asText(ext.token || '');
    var apiPath = asText(ext.path || (ver === 118 ? cfg.vodPath : ver > 119 ? cfg.qijiPath : cfg.defaultPath));
    var indexPrefix = ext.index !== undefined ? asText(ext.index) : (ver < 119 ? '' : 'index/');
    var initMethod = asText(ext.init || (ver > 122 ? 'initV4' : ver === 122 ? 'initV122' : ver === 120 ? 'initV120' : 'initV119'));
    var detailMethod = asText(ext.detail || (ver > 120 ? 'vodDetail3' : ver === 120 ? 'vodDetail2' : 'vodDetail'));
    var filterMethod = asText(ext.filter || 'typeFilterVodList');
    var searchMethod = asText(ext.search || 'searchList');
    var parseMethod = asText(ext.vodParse || 'vodParse');
    var sessionId = '';
    var playerMap = Object.create(null);
    var typeList = [];
    var bannerList = [];
    var initialized = false;

    function decryptPayload(raw) {
      var clean = asText(raw).trim();
      if (!clean) return {};
      if (clean.charAt(0) === '{' || clean.charAt(0) === '[') return JSON.parse(clean);
      if (!aesKey) abort('drpy_source_response');
      return JSON.parse(aesCbcDecrypt(clean, aesKey, aesIv));
    }

    function buildHeaders() {
      var ts = String(Math.floor(Date.now() / 1000));
      var sign = aesKey ? aesCbcEncrypt(ts, aesKey, aesIv) : CryptoJS.MD5(ts).toString();
      var hdr = {
        'User-Agent': ua,
        'Content-Type': 'application/x-www-form-urlencoded',
        'app-version-code': verStr,
        'App-Version-Code': verStr,
        'app-platform': 'android',
        'app-user-device-id': deviceId,
        'App-Device-Id': deviceId,
        'app-api-verify-time': ts,
        'app-api-verify-sign': sign
      };
      if (token) hdr['app-user-token'] = token;
      if (sessionId) hdr['app-session-id'] = sessionId;
      if (typeof ext.header === 'string' && ext.header.trim().charAt(0) === '{') {
        try { Object.assign(hdr, JSON.parse(ext.header)); } catch (_) {}
      } else if (isPlainObject(ext.header)) {
        Object.assign(hdr, ext.header);
      }
      return hdr;
    }

    function apiPost(method, formObj) {
      var fp = formObj || {};
      var pairs = [];
      Object.keys(fp).forEach(function (k) {
        if (fp[k] !== undefined && fp[k] !== null) {
          pairs.push(encodeURIComponent(k) + '=' + encodeURIComponent(asText(fp[k])));
        }
      });
      var res = requestHttp(host + apiPath + indexPrefix + method, {
        method: 'POST',
        headers: buildHeaders(),
        body: pairs.join('&')
      });
      if (res.code < 200 || res.code >= 300) abort();
      var outer;
      try { outer = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      if (isPlainObject(outer) && asText(outer.msg)) assertNoChallenge(outer.msg);
      if (!isPlainObject(outer)) abort('drpy_source_response');
      return outer.data !== undefined ? decryptPayload(outer.data) : outer;
    }

    function ensureInit() {
      if (initialized) return;
      initialized = true;
      if (!host && domainSpec) {
        var candidates = domainSpec.split('|');
        for (var i = 0; i < candidates.length; i++) {
          var candUrl = candidates[i].trim();
          if (!/^https?:\/\//i.test(candUrl)) continue;
          try {
            var dr = req(candUrl, { timeout: 4000, headers: { 'User-Agent': ua } });
            if (dr && dr.code >= 200 && dr.code < 300 && typeof dr.content === 'string') {
              var body = dr.content.trim();
              var picked = '';
              if (body.charAt(0) === '[') {
                var arr = JSON.parse(body);
                picked = arr[0] && (arr[0].domain || arr[0]);
              } else if (body.charAt(0) === '{') {
                var obj = JSON.parse(body);
                picked = obj.domain || (Array.isArray(obj.data) ? obj.data[0] : '');
              } else {
                picked = body.split(/[\r\n,]+/)[0].trim();
              }
              picked = asText(picked).trim();
              if (picked) {
                host = (/^https?:\/\//i.test(picked) ? picked : ('http://' + picked)).replace(/\/+$/, '');
                break;
              }
            }
          } catch (_) {}
        }
      }
      if (!host) host = cfg.origin;
      if (useRsa) {
        try {
          var pkData = apiPost('getPublicKey', {});
          var pem = asText(pkData && pkData.public_key).trim();
          if (pem) {
            if (pem.indexOf('BEGIN') < 0) pem = '-----BEGIN PUBLIC KEY-----\n' + pem + '\n-----END PUBLIC KEY-----';
            var nextKey = randomHex(16);
            var hs = apiPost('handshake', { encrypted_key: rsaPublicEncrypt(pem, utf8ToB64(nextKey)) });
            if (isPlainObject(hs) && hs.session_id) {
              sessionId = asText(hs.session_id);
              aesKey = nextKey;
              aesIv = nextKey;
            }
          }
        } catch (_) {
          globalThis.__drpyUnsupported = null;
        }
      }
      var initData = apiPost(initMethod, {});
      if (isPlainObject(initData)) {
        typeList = Array.isArray(initData.type_list) ? initData.type_list : [];
        bannerList = Array.isArray(initData.banner_list) ? initData.banner_list : (Array.isArray(initData.recommend_list) ? initData.recommend_list : []);
        (Array.isArray(initData.player_list) ? initData.player_list : []).forEach(function (p) {
          if (isPlainObject(p) && (p.from || p.code)) playerMap[asText(p.from || p.code)] = p;
        });
      }
    }

    function mapCard(it) {
      if (!isPlainObject(it)) return null;
      var id = asText(it.vod_id).trim();
      var name = asText(it.vod_name).trim();
      if (!id || !name) return null;
      return {
        vod_id: id,
        vod_name: name,
        vod_pic: sanitizePoster(it.vod_pic, host + '/'),
        vod_remarks: asText(it.vod_remarks).trim()
      };
    }

    __drpy.home = function () {
      ensureInit();
      var classes = typeList.map(function (t) {
        return isPlainObject(t) && t.type_id && t.type_name ? { type_id: asText(t.type_id), type_name: asText(t.type_name) } : null;
      }).filter(Boolean);
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () {
      ensureInit();
      var list = bannerList.map(mapCard).filter(Boolean);
      typeList.forEach(function (t) {
        if (isPlainObject(t) && Array.isArray(t.recommend_list)) {
          t.recommend_list.forEach(function (v) {
            var card = mapCard(v);
            if (card) list.push(card);
          });
        }
      });
      return { list: list };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var ex = extend || {};
      var data = apiPost(filterMethod, {
        type_id: asText(tid),
        page: String(page),
        class: asText(ex.class || ''),
        area: asText(ex.area || ''),
        lang: asText(ex.lang || ''),
        year: asText(ex.year || ''),
        sort: asText(ex.by || '')
      });
      var rows = isPlainObject(data) && Array.isArray(data.recommend_list) ? data.recommend_list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      ensureInit();
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var data = apiPost(searchMethod, { keywords: kw, type_id: '0', page: String(page) });
      var rows = isPlainObject(data) && Array.isArray(data.search_list) ? data.search_list : (Array.isArray(data) ? data : []);
      var list = rows.map(mapCard).filter(Boolean);
      return { page: page, pagecount: list.length >= 15 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      ensureInit();
      var vid = asText(id).trim();
      var data = apiPost(detailMethod, { vod_id: vid });
      var vod = isPlainObject(data) && isPlainObject(data.vod) ? data.vod : (isPlainObject(data) ? data : {});
      var playList = Array.isArray(data.vod_play_list) ? data.vod_play_list : (Array.isArray(vod.vod_play_list) ? vod.vod_play_list : []);
      var froms = [];
      var groups = [];
      playList.forEach(function (line, idx) {
        if (!isPlainObject(line)) return;
        var pInfo = isPlainObject(line.player_info) ? line.player_info : (playerMap[asText(line.from)] || {});
        var lineName = asText(pInfo.show || line.show || line.from || ('线路' + (idx + 1))).trim();
        var parseApi = asText(line.parse_api || pInfo.parse || pInfo.parse_api).trim();
        var parseType = asText(line.player_parse_type || pInfo.player_parse_type || pInfo.parse_type || '0').trim();
        var lineUa = asText(pInfo.user_agent || ua);
        var eps = [];
        (Array.isArray(line.urls) ? line.urls : []).forEach(function (ep, eIdx) {
          if (!isPlainObject(ep)) return;
          var rawU = asText(ep.url).trim();
          if (!rawU) return;
          var epName = asText(ep.name || ('第' + (eIdx + 1) + '集')).replace(/[$#]/g, ' ').trim();
          var payload = JSON.stringify({
            url: rawU,
            parse_api: parseApi,
            player_parse_type: parseType,
            token: asText(ep.token).trim(),
            ua: lineUa,
            vod_id: vid,
            player_source_id: asText(line.player_source_id || ''),
            episode_index: asText(ep.episode_index !== undefined ? ep.episode_index : eIdx)
          });
          eps.push(epName + '$' + utf8ToB64(payload));
        });
        if (eps.length) {
          froms.push(lineName);
          groups.push(eps.join('#'));
        }
      });
      return {
        list: [{
          vod_id: vid,
          vod_name: asText(vod.vod_name || vid).trim(),
          vod_pic: sanitizePoster(vod.vod_pic, host + '/'),
          type_name: asText(vod.vod_class).trim(),
          vod_year: asText(vod.vod_year).trim(),
          vod_area: asText(vod.vod_area).trim(),
          vod_remarks: asText(vod.vod_remarks).trim(),
          vod_actor: asText(vod.vod_actor).trim(),
          vod_director: asText(vod.vod_director).trim(),
          vod_content: cleanText(vod.vod_content || vod.vod_blurb),
          vod_play_from: froms.join('$$$'),
          vod_play_url: groups.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      ensureInit();
      var meta = {};
      try { meta = JSON.parse(b64ToUtf8(id)); } catch (_) { meta = { url: asText(id) }; }
      var rawU = asText(meta.url).trim();
      var parseApi = asText(meta.parse_api).trim();
      var parseType = asText(meta.player_parse_type || '0');
      var playHdr = { 'User-Agent': asText(meta.ua || ua) };
      if (isDirectMedia(rawU) && parseType !== '2') {
        return { parse: 0, url: resolveEndpoint(rawU, host + '/').url, header: playHdr };
      }
      if (parseType === '2' || !/^https?:\/\//i.test(rawU)) {
        try {
          var pd = apiPost(parseMethod, {
            parse_api: parseApi,
            url: aesKey ? aesCbcEncrypt(rawU, aesKey, aesIv) : rawU,
            token: asText(meta.token),
            player_parse_type: parseType,
            vod_id: asText(meta.vod_id),
            player_source_id: asText(meta.player_source_id),
            episode_index: asText(meta.episode_index)
          });
          var inner = isPlainObject(pd) && pd.json ? (typeof pd.json === 'string' ? JSON.parse(pd.json) : pd.json) : pd;
          var resolved = asText(isPlainObject(inner) ? (inner.url || inner.play_url) : '').trim();
          if (resolved) return { parse: 0, url: resolveEndpoint(resolved).url, header: playHdr };
        } catch (err) {
          if (err && /^drpy_verification/.test(err.message)) throw err;
          globalThis.__drpyUnsupported = null;
        }
      }
      if (parseApi && /^https?:\/\//i.test(parseApi)) {
        var res = requestHttp(parseApi + encodeURIComponent(rawU), { headers: playHdr });
        var doc;
        try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_media_unresolved'); }
        var streamUrl = asText((isPlainObject(doc.data) ? doc.data.url : '') || doc.url).trim();
        if (streamUrl) return { parse: 0, url: resolveEndpoint(streamUrl).url, header: playHdr };
      }
      if (/^https?:\/\//i.test(rawU)) return { parse: 0, url: resolveEndpoint(rawU).url, header: playHdr };
      abort('drpy_media_unresolved');
    };
  }

  function installNewCz() {
    var host = pickHostFromExtOrDefault(cfg.defaultHost);

    function candidateHosts() {
      var seeds = [host];
      if (cfg.altHost) seeds.push(asText(cfg.altHost).replace(/\/+$/, ''));
      var out = [];
      var seen = Object.create(null);
      function add(h) {
        var clean = asText(h).trim().replace(/\/+$/, '');
        if (clean && !seen[clean]) { seen[clean] = 1; out.push(clean); }
      }
      seeds.forEach(function (seed) {
        add(seed);
        var m = /^(https?:)\/\/([^/?#:]+)(:\d+)?(?:[/?#]|$)/i.exec(asText(seed).trim());
        if (m) {
          if (m[2].indexOf('www.') === 0) add(m[1] + '//' + m[2].slice(4) + (m[3] || ''));
          else if (!/^\d+\.\d+\.\d+\.\d+$/.test(m[2]) && m[2].split('.').length === 2) add(m[1] + '//www.' + m[2] + (m[3] || ''));
        }
      });
      return out;
    }

    function fetchHtml(pathOrUrl) {
      var hosts = candidateHosts();
      var raw = asText(pathOrUrl).trim();
      var rel = /^https?:\/\//i.test(raw)
        ? (raw.replace(/^https?:\/\/[^/?#]+/i, '').split('#')[0] || '/')
        : (!raw ? '/' : (raw.charAt(0) === '/' ? raw : ('/' + raw)));
      var sawChallenge = false;
      for (var i = 0; i < hosts.length; i++) {
        var base = hosts[i];
        var target = resolveEndpoint(base + rel, base + '/').url;
        var opts = { timeout: 4500, headers: { 'User-Agent': cfg.userAgent, 'Accept-Language': 'zh-CN,zh;q=0.9', Referer: base + '/' } };
        var res = requestSoft(target, opts);
        if (!res.ok && !res.challenge && res.code === 0) res = requestSoft(target, opts);
        if (res.challenge) sawChallenge = true;
        if (res.ok) {
          host = base;
          return res.content;
        }
      }
      abort(sawChallenge ? 'drpy_verification_required' : 'drpy_source_unavailable');
    }

    function parseList(html) {
      var nodes = pdfa(html, 'div.bt_img.mi_ne_kd > ul > li');
      if (!nodes.length) nodes = pdfa(html, 'div.mi_ne_kd > ul > li');
      return nodes.map(function (li) {
        var href = pdfh(li, 'a&&href');
        var name = pdfh(li, 'h3.dytit a&&Text') || pdfh(li, 'img&&alt');
        if (!href || !name) return null;
        return {
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(li, 'img&&data-original') || pdfh(li, 'img&&src'), host + '/'),
          vod_remarks: pdfh(li, 'div.hdinfo > span&&Text') || pdfh(li, 'div.jidi > span&&Text')
        };
      }).filter(Boolean);
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '/movie_bt_series/dyy', type_name: '电影' },
          { type_id: '/movie_bt_series/dianshiju', type_name: '电视剧' },
          { type_id: '/movie_bt_series/guochanju', type_name: '国产剧' },
          { type_id: '/movie_bt_series/mj', type_name: '美剧' },
          { type_id: '/movie_bt_series/hj', type_name: '韩剧' },
          { type_id: '/movie_bt_series/rj', type_name: '日剧' },
          { type_id: '/dongmanjuchangban', type_name: '动漫' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () { return { list: parseList(fetchHtml('/')) }; };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var path = asText(tid).replace(/\/+$/, '') + (page > 1 ? ('/page/' + page) : '');
      var list = parseList(fetchHtml(path));
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 25, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var res = requestHttp(cfg.searchApi + encodeURIComponent(kw), { headers: { 'User-Agent': cfg.userAgent } });
      var list = asText(res.content).trim().split('$$$').filter(Boolean).map(function (row) {
        var cols = row.split('|');
        if (cols.length < 2) return null;
        return {
          vod_id: host + '/movie/' + cols[0].trim() + '.html',
          vod_name: cols[1].trim(),
          vod_pic: sanitizePoster(cols[2] || '', host + '/'),
          vod_remarks: (cols[3] || '').trim()
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var html = fetchHtml(id);
      var eps = pdfa(html, 'div.paly_list_btn a').map(function (a) {
        var h = pdfh(a, 'a&&href');
        var t = pdfh(a, 'a&&Text');
        return (h && t) ? (t.replace(/[$#]/g, ' ').trim() + '$' + h) : '';
      }).filter(Boolean);
      return {
        list: [{
          vod_id: asText(id),
          vod_name: pdfh(html, 'div.dytext h1&&Text') || pdfh(html, 'h1&&Text') || asText(id),
          vod_pic: sanitizePoster(pdfh(html, 'div.dyimg img&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'div.yp_context&&Html')),
          vod_play_from: eps.length ? '厂长直连' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var html = fetchHtml(id);
      var dncryMatch = /"([^"]+)";var [\d\w]+=function dncry.*?Utf8\.parse\("([\d\w]+)".*?Utf8\.parse\(([\d]+)\)/.exec(html);
      if (dncryMatch) {
        var decrypted = aesCbcDecrypt(dncryMatch[1], dncryMatch[2], dncryMatch[3]);
        var uMatch = /url:\s*["']([^"']+)["']/.exec(decrypted) || /(https?:\/\/[^\s"'<>]+\.(?:m3u8|mp4)[^\s"'<>]*)/i.exec(decrypted);
        if (uMatch && uMatch[1]) {
          return { parse: 0, url: resolveEndpoint(uMatch[1]).url, header: { 'User-Agent': cfg.playUa, Referer: host + '/' } };
        }
      }
      var iframeSrc = pdfh(html, 'iframe&&src');
      if (iframeSrc) {
        var iframeUrl = resolveEndpoint(iframeSrc, host + '/').url;
        var iframeHtml = requestHttp(iframeUrl, { headers: { 'User-Agent': cfg.playUa, Referer: host + '/' } }).content;
        var v2Match = /result_v2\s*=\s*(\{[^;]+\})/.exec(iframeHtml);
        if (v2Match) {
          try {
            var v2Obj = JSON.parse(v2Match[1]);
            if (v2Obj.data) {
              var revHex = v2Obj.data.split('').reverse().join('');
              var decoded = '';
              for (var i = 0; i < revHex.length; i += 2) decoded += String.fromCharCode(parseInt(revHex.substr(i, 2), 16));
              var mid = (decoded.length - 7) / 2;
              var finalUrl = decoded.substring(0, mid) + decoded.substring(mid + 7);
              if (/^https?:\/\//i.test(finalUrl)) return { parse: 0, url: resolveEndpoint(finalUrl).url, header: { 'User-Agent': cfg.playUa } };
            }
          } catch (_) {}
        }
        var m3u8 = /["'](https?:\/\/[^"']+\.(?:m3u8|mp4)[^"']*)["']/i.exec(iframeHtml);
        if (m3u8 && m3u8[1]) return { parse: 0, url: resolveEndpoint(m3u8[1]).url, header: { 'User-Agent': cfg.playUa, Referer: iframeUrl } };
      }
      var direct = /["'](https?:\/\/[^"']+\.(?:m3u8|mp4)[^"']*)["']/i.exec(html);
      if (direct && direct[1]) return { parse: 0, url: resolveEndpoint(direct[1]).url, header: { 'User-Agent': cfg.playUa, Referer: host + '/' } };
      abort('drpy_media_unresolved');
    };
  }

  function installLibvio() {
    var host = pickHostFromExtOrDefault(cfg.defaultHost);
    var headers = { Referer: host + '/' };
    var hdrLines = asText(cfg.headersBlock).split('\n');
    for (var i = 0; i + 1 < hdrLines.length; i += 2) {
      headers[hdrLines[i].trim()] = hdrLines[i + 1].trim();
    }

    function fetchHtml(pathOrUrl) {
      var res = requestHttp(resolveEndpoint(pathOrUrl, host + '/').url, { headers: headers });
      if (res.code < 200 || res.code >= 400) abort();
      return res.content;
    }
    function parseList(html) {
      return pdfa(html, 'ul.stui-vodlist li').map(function (li) {
        var href = pdfh(li, 'a.stui-vodlist__thumb&&href') || pdfh(li, 'h4 a&&href');
        var title = pdfh(li, 'a.stui-vodlist__thumb&&title') || pdfh(li, 'h4 a&&Text');
        if (!href || !title) return null;
        return {
          vod_id: href,
          vod_name: title,
          vod_pic: sanitizePoster(pdfh(li, 'a.stui-vodlist__thumb&&data-original') || pdfh(li, 'img&&src'), host + '/'),
          vod_remarks: pdfh(li, 'span.pic-text&&Text')
        };
      }).filter(Boolean);
    }

    __drpy.home = function () {
      var html = fetchHtml(host + '/');
      var classes = [];
      pdfa(html, 'ul.stui-header__menu li a').forEach(function (a) {
        var m = /\/type\/(\d+)\.html/.exec(pdfh(a, 'a&&href'));
        var text = pdfh(a, 'a&&Text');
        if (m && text) classes.push({ type_id: m[1], type_name: text });
      });
      if (!classes.length) {
        classes = [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '剧集' },
          { type_id: '4', type_name: '动漫' },
          { type_id: '15', type_name: '日韩剧' },
          { type_id: '16', type_name: '欧美剧' }
        ];
      }
      return { class: classes, filters: {} };
    };
    __drpy.homeVod = function () { return { list: parseList(fetchHtml(host + '/')) }; };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var list = parseList(fetchHtml('/show/' + encodeURIComponent(asText(tid)) + '--------' + page + '---.html'));
      return { page: page, pagecount: list.length >= 12 ? page + 1 : page, limit: 24, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 10, total: 0, list: [] };
      var res = requestHttp(host + '/index.php/ajax/suggest?mid=1&wd=' + encodeURIComponent(kw) + '&limit=10&timestamp=' + Date.now(), { headers: headers });
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { return { page: 1, pagecount: 1, limit: 10, total: 0, list: [] }; }
      var rows = isPlainObject(doc) && Array.isArray(doc.list) ? doc.list : [];
      var list = rows.map(function (it) {
        if (!isPlainObject(it) || !it.id || !it.name) return null;
        return {
          vod_id: '/detail/' + it.id + '.html',
          vod_name: asText(it.name),
          vod_pic: sanitizePoster(it.pic, host + '/'),
          vod_remarks: ''
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: 10, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var html = fetchHtml(id);
      var panels = pdfa(html, 'div.stui-vodlist__head');
      if (!panels.length) panels = pdfa(html, 'div.playlist-panel');
      var froms = [];
      var groups = [];
      panels.forEach(function (panel, idx) {
        var head = pdfh(panel, 'h3&&Text') || pdfh(panel, 'div.panel-head&&Text') || ('线路' + (idx + 1));
        if (/下载|字幕/.test(head)) return;
        var eps = [];
        pdfa(panel, 'ul li a').forEach(function (a) {
          var h = pdfh(a, 'a&&href');
          var t = pdfh(a, 'a&&Text');
          if (!h || !t) return;
          eps.push(t.replace(/[$#]/g, ' ').trim() + '$' + (isCloudShare(h) ? ('mmshare://' + h) : h));
        });
        if (eps.length) {
          froms.push(head.trim());
          groups.push(eps.join('#'));
        }
      });
      return {
        list: [{
          vod_id: asText(id),
          vod_name: pdfh(html, 'h1.title&&Text') || pdfh(html, 'h1&&Text') || asText(id),
          vod_pic: sanitizePoster(pdfh(html, 'div.stui-content__thumb img&&data-original') || pdfh(html, 'div.stui-content__thumb img&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'span.detail-content&&Html') || pdfh(html, 'p.desc&&Html')),
          vod_play_from: froms.join('$$$'),
          vod_play_url: groups.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var playHdr = { 'User-Agent': cfg.playUa, Referer: host + '/' };
      if (isDirectMedia(id)) return { parse: 0, url: resolveEndpoint(id, host + '/').url, header: playHdr };
      var html = fetchHtml(id);
      var match = /var\s+player_aaaa\s*=\s*(\{[\s\S]*?\})\s*</.exec(html);
      if (match) {
        var pData = JSON.parse(match[1]);
        var rawU = asText(pData.url).trim();
        if (pData.encrypt === 1 || pData.encrypt === '1') rawU = unescape(rawU);
        else if (pData.encrypt === 2 || pData.encrypt === '2') rawU = unescape(b64ToUtf8(rawU));
        if (isCloudShare(rawU)) abort('drpy_media_protocol');
        if (isDirectMedia(rawU)) return { parse: 0, url: resolveEndpoint(rawU, host + '/').url, header: playHdr };
        var fromCode = asText(pData.from);
        var parsers = [host + '/vid/plyr/vr2.php?url=', host + '/vid/ty4.php?url=', host + '/vid/yd.php?url='];
        if (fromCode) parsers.unshift(host + '/vid/' + fromCode + '.php?url=');
        for (var p = 0; p < parsers.length; p++) {
          try {
            var jr = req(parsers[p] + encodeURIComponent(rawU), { timeout: 6000, headers: playHdr });
            if (jr && jr.code >= 200 && jr.code < 300 && typeof jr.content === 'string') {
              var m = /urls\s*=\s*['"](https?:\/\/[^'"]+)['"]/i.exec(jr.content) || /["'](https?:\/\/[^"']+\.(?:m3u8|mp4)[^"']*)["']/i.exec(jr.content);
              if (m && m[1]) return { parse: 0, url: resolveEndpoint(m[1]).url, header: playHdr };
            }
          } catch (_) {}
        }
      }
      abort('drpy_media_unresolved');
    };
  }

  function installYgp() {
    var host = asText(cfg.defaultHost).replace(/\/+$/, '');
    var headers = { 'User-Agent': cfg.userAgent, 'Accept-Language': 'zh-CN,zh;q=0.9', Referer: host + '/' };

    function fetchHtml(pathOrUrl) {
      var res = requestHttp(resolveEndpoint(pathOrUrl, host + '/').url, { headers: headers });
      if (res.code < 200 || res.code >= 400) abort();
      return res.content;
    }
    function parseList(html) {
      var nodes = pdfa(html, 'div.m_list div.item');
      if (!nodes.length) nodes = pdfa(html, 'ul.mov_list li');
      if (!nodes.length) nodes = pdfa(html, 'div.box-item');
      return nodes.map(function (it) {
        var href = pdfh(it, 'a&&href');
        var name = pdfh(it, 'h3&&Text') || pdfh(it, 'a&&title') || pdfh(it, 'p&&Text');
        if (!href || !name) return null;
        return {
          vod_id: href,
          vod_name: name,
          vod_pic: sanitizePoster(pdfh(it, 'img&&src'), host + '/'),
          vod_remarks: pdfh(it, 'span&&Text')
        };
      }).filter(Boolean);
    }

    __drpy.home = function () {
      var filters = {};
      try { filters = JSON.parse(cfg.filtersJson); } catch (_) {}
      return { class: [{ type_id: 'allmovies', type_name: '最新预告' }], filters: filters };
    };
    __drpy.homeVod = function () { return { list: parseList(fetchHtml(host + '/')) }; };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var list = parseList(fetchHtml(host + '/' + asText(tid).replace(/^\/+/, '') + '?page=' + page));
      return { page: page, pagecount: list.length ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var list = parseList(fetchHtml(host + '/?keyword=' + encodeURIComponent(kw) + '&view=search'));
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var html = fetchHtml(id);
      var eps = [];
      pdfa(html, 'div.tlist-bbs-tdtitle a, video source, a[href*="play"]').forEach(function (el, idx) {
        var h = pdfh(el, 'source&&src') || pdfh(el, 'a&&href');
        var t = pdfh(el, 'a&&Text') || ('预告片' + (idx + 1));
        if (h) eps.push(t.replace(/[$#]/g, ' ').trim() + '$' + h);
      });
      if (!eps.length) {
        var mp4 = /["'](https?:\/\/[^"']+\.mp4[^"']*)["']/i.exec(html);
        if (mp4 && mp4[1]) eps.push('预告片$' + mp4[1]);
      }
      return {
        list: [{
          vod_id: asText(id),
          vod_name: pdfh(html, 'h1.movie-name&&Text') || pdfh(html, 'h1&&Text') || asText(id),
          vod_pic: sanitizePoster(pdfh(html, 'div.inner-wrapper img&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'div.movie-desc&&Html') || pdfh(html, 'p.summary&&Html')),
          vod_play_from: eps.length ? '预告专线' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      if (isDirectMedia(id)) return { parse: 0, url: resolveEndpoint(id, host + '/').url, header: headers };
      var html = fetchHtml(id);
      var match = /["'](https?:\/\/[^"']+\.(?:mp4|m3u8)[^"']*)["']/i.exec(html);
      if (match && match[1]) return { parse: 0, url: resolveEndpoint(match[1]).url, header: headers };
      abort('drpy_media_unresolved');
    };
  }

  function installJumiTv() {
    var apiHosts = (Array.isArray(cfg.apiHosts) && cfg.apiHosts.length ? cfg.apiHosts : []).slice();
    var playHosts = (Array.isArray(cfg.playHosts) && cfg.playHosts.length ? cfg.playHosts : []).slice();
    var ua = asText(cfg.userAgent || 'okhttp/3.12.11');
    var headers = { 'User-Agent': ua };

    function rc4DecodeHex(rawText, keyStr) {
      var trimmed = asText(rawText).replace(/^\uFEFF/, '').trim();
      if (!trimmed) return '';
      if (trimmed.charAt(0) === '{' || trimmed.charAt(0) === '[') return trimmed;
      var hex = trimmed.replace(/\s+/g, '');
      if (!/^[0-9a-fA-F]+$/.test(hex) || (hex.length & 1) !== 0) return trimmed;
      var key = [];
      for (var i = 0; i < keyStr.length; i++) key.push(keyStr.charCodeAt(i) & 0xff);
      var sbox = new Array(256);
      for (i = 0; i < 256; i++) sbox[i] = i;
      var j = 0;
      var tmp;
      for (i = 0; i < 256; i++) {
        j = (j + sbox[i] + key[i % key.length]) & 255;
        tmp = sbox[i]; sbox[i] = sbox[j]; sbox[j] = tmp;
      }
      var len = hex.length >> 1;
      var out = new Uint8Array(len);
      var a = 0;
      var b = 0;
      for (i = 0; i < len; i++) {
        a = (a + 1) & 255;
        b = (b + sbox[a]) & 255;
        tmp = sbox[a]; sbox[a] = sbox[b]; sbox[b] = tmp;
        out[i] = parseInt(hex.substr(i * 2, 2), 16) ^ sbox[(sbox[a] + sbox[b]) & 255];
      }
      if (typeof TextDecoder === 'function') {
        try { return new TextDecoder('utf-8').decode(out); } catch (_) {}
      }
      var bin = '';
      for (i = 0; i < out.length; i++) bin += String.fromCharCode(out[i]);
      try { return decodeURIComponent(escape(bin)); } catch (_) { return bin; }
    }

    function callApi(path) {
      var hosts = apiHosts.length ? apiHosts : [asText(cfg.origin).replace(/^https?:\/\//i, '').replace(/:\d+$/, '')];
      var scheme = asText(cfg.scheme || 'http://');
      var port = asText(cfg.apiPort || ':1122');
      var prefix = asText(cfg.apiPrefix || '/api.php/localhost');
      for (var i = 0; i < hosts.length; i++) {
        var h = asText(hosts[i]).trim();
        if (!h) continue;
        var res = requestSoft(scheme + h + port + prefix + path, { headers: headers, timeout: 5500 });
        if (res && res.ok && asText(res.content)) {
          try {
            var doc = JSON.parse(rc4DecodeHex(res.content, asText(cfg.rc4Key)));
            if (i > 0) {
              apiHosts.splice(i, 1);
              apiHosts.unshift(h);
            }
            return doc;
          } catch (_) {}
        }
      }
      abort('drpy_source_unavailable');
    }

    function mapItems(arr) {
      if (!Array.isArray(arr)) return [];
      return arr.map(function (it) {
        if (!isPlainObject(it)) return null;
        var nl = asText(it.nextlink);
        var idMatch = /ids=(\d+)/.exec(nl);
        var id = idMatch ? idMatch[1] : (/^\d+$/.test(nl) ? nl : asText(it.id));
        if (!id) return null;
        return {
          vod_id: id,
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.pic),
          vod_remarks: asText(it.state)
        };
      }).filter(Boolean);
    }

    function mapTopItems(arr) {
      if (!Array.isArray(arr)) return [];
      return arr.map(function (it) {
        if (!isPlainObject(it) || !it.id) return null;
        return {
          vod_id: String(it.id),
          vod_name: asText(it.tjinfo),
          vod_pic: sanitizePoster(it.tjpicurl),
          vod_remarks: ''
        };
      }).filter(Boolean);
    }

    function loadFilters() {
      try {
        var raw = callApi(asText(cfg.flitterPath));
        if (!isPlainObject(raw)) return {};
        var out = {};
        Object.keys(raw).forEach(function (k) {
          var groups = raw[k];
          if (!Array.isArray(groups)) return;
          var arr = [];
          groups.forEach(function (grp) {
            if (!isPlainObject(grp) || !asText(grp.field)) return;
            var vals = [{ n: '全部', v: '' }];
            if (Array.isArray(grp.values)) {
              grp.values.forEach(function (v) {
                var s = asText(v);
                if (s) vals.push({ n: s, v: s });
              });
            }
            arr.push({ key: asText(grp.field), name: asText(grp.name), value: vals });
          });
          if (arr.length) out[k] = arr;
        });
        return out;
      } catch (_) {
        return {};
      }
    }

    __drpy.home = function () {
      var ts = String(Date.now());
      var cats = callApi(asText(cfg.catPath) + ts + '&tt=' + ts);
      var classes = [];
      if (Array.isArray(cats)) {
        cats.forEach(function (c) {
          if (!isPlainObject(c) || Number(c.type_status) === 0) return;
          var tid = asText(c.type_en || c.type_id);
          var tname = asText(c.type_name);
          if (tid && tname) classes.push({ type_id: tid, type_name: tname });
        });
      }
      var list = [];
      try {
        var topDoc = callApi(asText(cfg.topPath));
        list = mapTopItems(topDoc && topDoc.data);
      } catch (_) {}
      return { class: classes, list: list, filters: loadFilters() };
    };
    __drpy.homeVod = function () {
      var topDoc = callApi(asText(cfg.topPath));
      return { list: mapTopItems(topDoc && topDoc.data) };
    };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var path = asText(cfg.listPath) + encodeURIComponent(asText(tid || '1')) + '&page=' + page;
      if (isPlainObject(extend)) {
        Object.keys(extend).forEach(function (k) {
          if (k !== 'filters' && asText(extend[k])) {
            path += '&' + encodeURIComponent(k) + '=' + encodeURIComponent(asText(extend[k]));
          }
        });
      }
      var doc = callApi(path);
      var list = mapItems(doc && doc.data);
      var pc = (doc && Number(doc.totalpage)) || (list.length >= 12 ? page + 1 : page);
      return { page: page, pagecount: pc, limit: 20, total: (doc && Number(doc.videonum)) || list.length, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var page = Math.max(1, Number(pg) || 1);
      var doc = callApi(asText(cfg.searchPath) + encodeURIComponent(kw) + '&page=' + page);
      var list = mapItems(doc && doc.data);
      var pc = (doc && Number(doc.totalpage)) || (list.length >= 12 ? page + 1 : page);
      return { page: page, pagecount: pc, limit: 20, total: (doc && Number(doc.videonum)) || list.length, list: list };
    };
    __drpy.detail = function (vid) {
      var doc = callApi(asText(cfg.detailPath) + encodeURIComponent(asText(vid)));
      if (!isPlainObject(doc)) abort('drpy_source_unavailable');
      var showMap = {};
      var playerArr = doc.player;
      if (typeof playerArr === 'string' && playerArr) {
        try { playerArr = JSON.parse(rc4DecodeHex(playerArr, asText(cfg.rc4Key))); } catch (_) { playerArr = []; }
      }
      if (Array.isArray(playerArr)) {
        playerArr.forEach(function (pl) {
          if (isPlainObject(pl) && asText(pl.from)) showMap[asText(pl.from)] = asText(pl.show || pl.from);
        });
      }
      var froms = [];
      var urls = [];
      if (isPlainObject(doc.videolist)) {
        Object.keys(doc.videolist).forEach(function (fk) {
          var epsArr = doc.videolist[fk];
          if (!Array.isArray(epsArr) || !epsArr.length) return;
          var eps = [];
          epsArr.forEach(function (ep, idx) {
            if (isPlainObject(ep) && asText(ep.url)) {
              eps.push((asText(ep.title) || ('第' + (idx + 1) + '集')).replace(/[$#]/g, ' ') + '$' + asText(ep.url));
            }
          });
          if (eps.length) {
            froms.push(showMap[fk] || fk);
            urls.push(eps.join('#'));
          }
        });
      }
      function joinField(val) {
        return Array.isArray(val) ? val.map(asText).filter(Boolean).join(',') : asText(val);
      }
      return {
        list: [{
          vod_id: asText(vid),
          vod_name: asText(doc.title),
          vod_pic: sanitizePoster(doc.img_url),
          type_name: joinField(doc.type),
          vod_year: asText(doc.pubtime),
          vod_area: joinField(doc.area),
          vod_remarks: asText(doc.trunk),
          vod_actor: joinField(doc.actor),
          vod_director: joinField(doc.director),
          vod_content: asText(doc.intro),
          vod_play_from: froms.join('$$$'),
          vod_play_url: urls.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id).trim();
      if (!raw) abort('drpy_media_unresolved');
      var scheme = asText(cfg.playScheme || 'http://');
      var portPath = asText(cfg.playPortPath || ':6001/Client/?url=');
      var appVal = asText(cfg.playApp || '10000');
      for (var i = 0; i < playHosts.length; i++) {
        var h = asText(playHosts[i]).trim();
        if (!h) continue;
        var res = requestSoft(scheme + h + portPath + encodeURIComponent(raw), {
          method: 'POST',
          data: 'app=' + encodeURIComponent(appVal) + '&key=' + encodeURIComponent(String(Date.now())),
          headers: { 'User-Agent': ua, 'Content-Type': 'application/x-www-form-urlencoded' },
          timeout: 6500
        });
        if (res && res.ok && asText(res.content)) {
          try {
            var pd = JSON.parse(rc4DecodeHex(res.content, asText(cfg.rc4Key)));
            var playUrl = asText(pd && pd.url).trim();
            if (/^https?:\/\//i.test(playUrl)) {
              return { parse: 0, url: resolveEndpoint(playUrl).url, header: headers };
            }
          } catch (_) {}
        }
      }
      if (/^https?:\/\//i.test(raw) && isDirectMedia(raw)) {
        return { parse: 0, url: resolveEndpoint(raw).url, header: headers };
      }
      abort('drpy_media_unresolved');
    };
  }

  var registry = {
    'jpys-v1': installJpys,
    'jpj-v1': installJpj,
    'nmyswv-v1': installNmyswv,
    'hmys-v1': installHmys,
    'app99-v1': installApp99,
    'appsx-v1': installAppSx,
    'newcz-v1': installNewCz,
    'libvio-v1': installLibvio,
    'ygp-v1': installYgp,
    'jumitv-v1': installJumiTv
  };
  var installer = registry[cfg.adapter];
  if (!installer) abort('drpy_source_unavailable');
  installer();
}

module.exports = function ftyVodRule(config) {
  if (!config || !SUPPORTED_VOD_ADAPTERS.includes(config.adapter) || !/^https?:\/\//.test(config.origin)) {
    throw Error('endpoint configuration required');
  }
  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule={title:' + JSON.stringify(config.adapter) + ',host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:10000,预处理:"js:rule._install();",_install:' + installVodRuntime.toString() + '};';
};
