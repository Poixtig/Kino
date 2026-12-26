// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const SUPPORTED_LIVE_ADAPTERS = Object.freeze([
  'kanqiu-v1', 'doubao-v1', 'livegz-v1', 'alllive-v1', 'tingshu275-v1', 'yueting-v1'
]);

function installLiveRuntime() {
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
  function assertNoChallenge(body) {
    var text = asText(body);
    if (!text) return;
    if (/(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|Checking your browser|系统安全验证|正在验证您的浏览器|人机验证|verify you are human|验证码不正确|请完成滑块验证|verifySlider|challenges\.cloudflare\.com|<title>\s*Just a moment\.\.\.\s*<\/title>|Attention Required!\s*\|\s*Cloudflare|cf-turnstile)/i.test(text) ||
        /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(text)) {
      abort('drpy_verification_required');
    }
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
  function bytesToB64(bytes) {
    var words = [];
    for (var i = 0; i < bytes.length; i++) {
      words[i >>> 2] |= (bytes[i] & 0xff) << (24 - (i % 4) * 8);
    }
    return CryptoJS.enc.Base64.stringify(CryptoJS.lib.WordArray.create(words, bytes.length));
  }
  function b64ToBytes(encoded) {
    var norm = asText(encoded).trim().replace(/-/g, '+').replace(/_/g, '/');
    while (norm.length % 4) norm += '=';
    var wa = CryptoJS.enc.Base64.parse(norm);
    var out = new Uint8Array(wa.sigBytes);
    for (var i = 0; i < wa.sigBytes; i++) {
      out[i] = (wa.words[i >>> 2] >>> (24 - (i % 4) * 8)) & 0xff;
    }
    return out;
  }
  function hexToBytes(hexStr) {
    var clean = asText(hexStr).replace(/\s+/g, '');
    var out = new Uint8Array(Math.floor(clean.length / 2));
    for (var i = 0; i < out.length; i++) {
      out[i] = parseInt(clean.substr(i * 2, 2), 16) || 0;
    }
    return out;
  }
  function bytesToHex(bytes) {
    var hex = '';
    for (var i = 0; i < bytes.length; i++) {
      hex += ('0' + (bytes[i] & 0xff).toString(16)).slice(-2);
    }
    return hex;
  }
  function requestHttp(url, options) {
    var response;
    try {
      response = req(url, Object.assign({ timeout: 10000 }, options || {}));
    } catch (err) {
      abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable');
    }
    if (!response || typeof response.content !== 'string') abort('drpy_source_unavailable');
    if (!options || options.buffer !== 2) assertNoChallenge(response.content);
    return response;
  }

  function installKanqiu() {
    var extHost = asText(cfg.extText).match(/^https?:\/\/[^\s|,;]+/i)
      ? asText(cfg.extText).split(/[|,;\s]+/)[0]
      : asText(cfg.defaultHost);
    var host = extHost.replace(/\/+$/, '');
    var headers = { 'User-Agent': cfg.userAgent, Referer: host + '/' };

    function xxteaDecodeB64(b64Data, keyStr) {
      var raw = b64ToBytes(b64Data);
      if (!raw.length) return '';
      function packLe32(buf) {
        var count = (buf.length & 3) === 0 ? (buf.length >>> 2) : ((buf.length >>> 2) + 1);
        var arr = new Uint32Array(count);
        for (var i = 0; i < buf.length; i++) arr[i >>> 2] |= buf[i] << ((i & 3) << 3);
        return arr;
      }
      var v = packLe32(raw);
      var keyBuf = new Uint8Array(16);
      for (var ki = 0; ki < 16 && ki < keyStr.length; ki++) keyBuf[ki] = keyStr.charCodeAt(ki) & 0xff;
      var k = packLe32(keyBuf);
      var n = v.length - 1;
      if (n < 1) return '';
      var delta = 0x9E3779B9;
      var rounds = Math.floor(6 + 52 / (n + 1));
      var sum = (rounds * delta) >>> 0;
      var y = v[0];
      var z;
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
      var outLen = v[n];
      var maxLen = n * 4;
      if (outLen < 0 || outLen > maxLen) outLen = maxLen;
      var out = new Uint8Array(outLen);
      for (var bi = 0; bi < outLen; bi++) out[bi] = (v[bi >>> 2] >>> ((bi & 3) << 3)) & 0xff;
      return b64ToUtf8(bytesToB64(out));
    }

    __drpy.home = function () {
      var filters = {};
      try { filters = JSON.parse(cfg.filtersJson); } catch (_) {}
      return {
        class: [
          { type_id: 'all', type_name: '全部比赛' },
          { type_id: '1', type_name: '篮球' },
          { type_id: '8', type_name: '足球' },
          { type_id: '29', type_name: '其他综合' }
        ],
        filters: filters
      };
    };
    __drpy.homeVod = function () { return __drpy.category('all', 1, true, {}); };
    __drpy.category = function (tid, pg, filter, extend) {
      var cat = asText((extend && extend.cateId) || tid);
      var url = (cat && cat !== 'all') ? (host + '/match/' + encodeURIComponent(cat) + '/live') : (host + '/');
      var html = requestHttp(url, { headers: headers }).content;
      var list = pdfa(html, '.list-group-item').map(function (item) {
        var href = pdfh(item, '.btn.btn-primary&&href') || pdfh(item, 'a[href*="/match/"]&&href');
        var title = cleanText(pdfh(item, '.row&&Html') || pdfh(item, '.list-group-item&&Text'));
        if (!href || !title) return null;
        return {
          vod_id: href,
          vod_name: title,
          vod_pic: sanitizePoster(pdfh(item, 'img&&src'), host + '/'),
          vod_remarks: pdfh(item, '.btn.btn-primary&&Text') || pdfh(item, '.btn.btn-default&&Text') || '直播'
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: list.length || 20, total: list.length, list: list };
    };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (id) {
      var pageUrl = resolveEndpoint(id, host + '/').url;
      var html = requestHttp(pageUrl, { headers: headers }).content;
      var eps = [];
      try {
        var linksRes = req(pageUrl.replace(/\/$/, '') + '-links', {
          timeout: 6000,
          headers: Object.assign({ 'X-Requested-With': 'XMLHttpRequest' }, headers)
        });
        if (linksRes && linksRes.code === 200 && typeof linksRes.content === 'string') {
          var body = linksRes.content.trim();
          if (body.charAt(0) !== '{' && body.charAt(0) !== '[') {
            try { body = xxteaDecodeB64(body.replace(/^"+|"+$/g, ''), cfg.xxteaKey); } catch (_) {}
          }
          var doc = JSON.parse(body);
          var arr = Array.isArray(doc) ? doc : (isPlainObject(doc) && Array.isArray(doc.links) ? doc.links : (isPlainObject(doc) && Array.isArray(doc.data) ? doc.data : []));
          arr.forEach(function (lk, idx) {
            if (isPlainObject(lk) && (lk.url || lk.id)) {
              eps.push(asText(lk.name || ('信号' + (idx + 1))).replace(/[$#]/g, ' ') + '$' + asText(lk.url || lk.id));
            }
          });
        }
      } catch (_) {}
      if (!eps.length) {
        pdfa(html, 'a[data-url], .play-btn, a[href*="play"]').forEach(function (node, idx) {
          var du = pdfh(node, 'a&&data-url') || pdfh(node, 'a&&href');
          var nm = pdfh(node, 'a&&Text') || ('直播源' + (idx + 1));
          if (du) eps.push(nm.replace(/[$#]/g, ' ').trim() + '$' + du);
        });
      }
      return {
        list: [{
          vod_id: asText(id),
          vod_name: cleanText(pdfh(html, 'title&&Text')) || '体育直播',
          vod_pic: sanitizePoster(pdfh(html, 'img.team-logo&&src'), host + '/'),
          vod_content: cleanText(pdfh(html, 'title&&Text')),
          vod_play_from: eps.length ? '看球直播' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id).trim();
      if (/\.(?:m3u8|flv|mp4)(?:[?#]|$)/i.test(raw)) {
        return { parse: 0, url: resolveEndpoint(raw, host + '/').url, header: headers };
      }
      var pageUrl = resolveEndpoint(raw, host + '/').url;
      var html = requestHttp(pageUrl, { headers: headers }).content;
      var match = /["'](https?:\/\/[^"']+\.(?:m3u8|flv|mp4)[^"']*)["']/i.exec(html);
      if (match && match[1]) {
        return { parse: 0, url: resolveEndpoint(match[1]).url, header: { 'User-Agent': cfg.userAgent, Referer: pageUrl } };
      }
      abort('drpy_media_unresolved');
    };
  }

  function installDoubao() {
    var host = asText(cfg.defaultHost).replace(/\/+$/, '');
    var headers = { 'User-Agent': cfg.userAgent, Accept: 'application/json', 'Accept-Language': 'zh-CN,zh;q=0.9', Referer: host + '/' };
    var useHomeSched = /\/home\/schedules/.test(asText(cfg.scheduleUrl));

    function fetchJson(url) {
      var res = requestHttp(url, { headers: headers });
      if (res.code < 200 || res.code >= 300) abort();
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      return isPlainObject(doc) ? (doc.data !== undefined ? doc.data : doc) : {};
    }
    function formatMatchTitle(m) {
      var homeTeam = asText(m.teamAName || m.homeTeamName || (m.homeTeam && m.homeTeam.name)).trim();
      var awayTeam = asText(m.teamBName || m.awayTeamName || (m.awayTeam && m.awayTeam.name)).trim();
      var league = asText(m.leagueName || m.competitionName || '').trim();
      if (homeTeam && awayTeam) return (league ? ('[' + league + '] ') : '') + homeTeam + ' VS ' + awayTeam;
      return asText(m.title || m.name || league || '赛事直播').trim();
    }
    function loadSchedules() {
      var today = new Date(Date.now() + 8 * 3600 * 1000).toISOString().slice(0, 10);
      var url = useHomeSched
        ? (cfg.scheduleUrl + '?startDate=' + today + '&days=5&category=all&continuous=true&pageSize=30&q=')
        : cfg.scheduleUrl;
      var data = fetchJson(url);
      var out = [];
      if (isPlainObject(data) && Array.isArray(data.items)) {
        data.items.forEach(function (it) {
          var m = isPlainObject(it) && isPlainObject(it.schedule) ? it.schedule : (isPlainObject(it) && isPlainObject(it.match) ? it.match : it);
          if (isPlainObject(m)) out.push(m);
        });
      } else if (isPlainObject(data) && Array.isArray(data.days)) {
        data.days.forEach(function (day) {
          var arr = isPlainObject(day) ? (day.live || day.schedules || day.list || []) : [];
          if (Array.isArray(arr)) arr.forEach(function (m) { if (isPlainObject(m)) out.push(m); });
        });
      } else if (Array.isArray(data)) {
        data.forEach(function (m) { if (isPlainObject(m)) out.push(m); });
      }
      return out;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: 'live', type_name: '赛事直播' },
          { type_id: 'replay_football', type_name: '足球回放' },
          { type_id: 'replay_basketball', type_name: '篮球回放' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () { return __drpy.category('live', 1, false, {}); };
    __drpy.category = function (tid, pg) {
      var page = Math.max(1, Number(pg) || 1);
      if (tid === 'replay_football' || tid === 'replay_basketball') {
        var dtype = tid === 'replay_football' ? 'football' : 'basketball';
        var pd = fetchJson(cfg.playbackUrl + '?page=' + page + '&pageSize=20&dataType=' + dtype);
        var rows = isPlainObject(pd) && Array.isArray(pd.items) ? pd.items : (Array.isArray(pd) ? pd : []);
        var list = rows.map(function (it) {
          if (!isPlainObject(it)) return null;
          var pb = isPlainObject(it.playback) ? it.playback : it;
          var sc = isPlainObject(it.schedule) ? it.schedule : it;
          var pid = asText(pb.id || it.id).trim();
          if (!pid) return null;
          return {
            vod_id: 'replay###' + pid,
            vod_name: formatMatchTitle(sc),
            vod_pic: sanitizePoster(sc.teamAImage || sc.homeTeamLogo, host + '/'),
            vod_remarks: '全场回放'
          };
        }).filter(Boolean);
        return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: 999, list: list };
      }
      var matches = loadSchedules();
      var vods = matches.map(function (m) {
        var mid = asText(m.id || m.scheduleId).trim();
        if (!mid) return null;
        return {
          vod_id: 'live###' + mid,
          vod_name: formatMatchTitle(m),
          vod_pic: sanitizePoster(m.teamAImage || m.homeTeamLogo, host + '/'),
          vod_remarks: asText(m.startTime || m.matchTime || '').replace('T', ' ').slice(5, 16)
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: vods.length || 30, total: vods.length, list: vods };
    };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (id) {
      var raw = asText(id);
      if (raw.indexOf('replay###') === 0) {
        var targetId = raw.slice(9);
        for (var p = 1; p <= 4; p++) {
          var pd = fetchJson(cfg.playbackUrl + '?page=' + p + '&pageSize=20&dataType=all');
          var items = isPlainObject(pd) && Array.isArray(pd.items) ? pd.items : [];
          for (var i = 0; i < items.length; i++) {
            var pb = isPlainObject(items[i].playback) ? items[i].playback : items[i];
            if (asText(pb.id || items[i].id) === targetId) {
              var sc = isPlainObject(items[i].schedule) ? items[i].schedule : items[i];
              var lines = Array.isArray(pb.lines) ? pb.lines : [];
              var eps = lines.map(function (ln, idx) {
                var pu = asText(ln.proxyUrl || ln.url).trim();
                if (!pu) return '';
                if (pu.charAt(0) === '/') pu = host + pu;
                return asText(ln.title || ('回放' + (idx + 1))).replace(/[$#]/g, ' ') + '$' + pu;
              }).filter(Boolean);
              return {
                list: [{
                  vod_id: raw,
                  vod_name: formatMatchTitle(sc),
                  vod_pic: sanitizePoster(sc.teamAImage, host + '/'),
                  vod_content: formatMatchTitle(sc),
                  vod_play_from: eps.length ? '全场回放' : '',
                  vod_play_url: eps.join('#')
                }]
              };
            }
          }
        }
        abort('drpy_source_response');
      }

      var matchId = raw.replace(/^live###/, '');
      var liveEps = [];
      var title = '赛事直播';
      var pic = '';
      loadSchedules().forEach(function (m) {
        if (asText(m.id || m.scheduleId) === matchId) {
          title = formatMatchTitle(m);
          pic = sanitizePoster(m.teamAImage || m.homeTeamLogo, host + '/');
          if (Array.isArray(m.signals)) {
            m.signals.forEach(function (sg, idx) {
              var u = asText(sg.url || sg.playUrl || sg.playId).trim();
              if (u) liveEps.push(asText(sg.name || ('信号' + (idx + 1))).replace(/[$#]/g, ' ') + '$' + u);
            });
          }
        }
      });
      if (!liveEps.length) {
        try {
          var sd = fetchJson(host + '/api/v1/public/signals/' + encodeURIComponent(matchId));
          var sigs = Array.isArray(sd) ? sd : (isPlainObject(sd) && Array.isArray(sd.signals) ? sd.signals : (isPlainObject(sd) && Array.isArray(sd.items) ? sd.items : []));
          sigs.forEach(function (sg, idx) {
            var u = asText(sg.url || sg.playUrl || sg.streamUrl || sg.id).trim();
            if (u) liveEps.push(asText(sg.name || sg.title || ('信号' + (idx + 1))).replace(/[$#]/g, ' ') + '$' + u);
          });
        } catch (_) {
          globalThis.__drpyUnsupported = null;
        }
      }
      return {
        list: [{
          vod_id: raw,
          vod_name: title,
          vod_pic: pic,
          vod_content: title,
          vod_play_from: liveEps.length ? '直播信号' : '',
          vod_play_url: liveEps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var raw = asText(id).trim();
      if (/^https?:\/\//i.test(raw)) return { parse: 0, url: resolveEndpoint(raw, host + '/').url, header: headers };
      var sd = fetchJson(host + '/api/v1/public/signals/' + encodeURIComponent(raw));
      var streamUrl = asText(isPlainObject(sd) ? (sd.url || sd.playUrl || sd.streamUrl) : '').trim();
      if (!streamUrl) abort('drpy_media_unresolved');
      return { parse: 0, url: resolveEndpoint(streamUrl, host + '/').url, header: headers };
    };
  }

  function installLiveGz() {
    var extHost = asText(cfg.extText).match(/^https?:\/\/[^\s|,;]+/i)
      ? asText(cfg.extText).split(/[|,;\s]+/)[0]
      : asText(cfg.defaultHost);
    var host = extHost.replace(/\/+$/, '');

    function aesEncrypt(jsonText) {
      return nodeCipher('encrypt', 'aes-128-cbc', utf8ToB64(cfg.aesKey), utf8ToB64(cfg.aesIv), utf8ToB64(jsonText), '').data;
    }
    function aesDecryptJson(cipherText) {
      var clean = asText(cipherText).trim().replace(/^"+|"+$/g, '');
      if (clean.charAt(0) === '{' || clean.charAt(0) === '[') return JSON.parse(clean);
      var plain = b64ToUtf8(nodeCipher('decrypt', 'aes-128-cbc', utf8ToB64(cfg.aesKey), utf8ToB64(cfg.aesIv), clean, '').data);
      return JSON.parse(plain);
    }
    function postEncrypted(path, bodyObj) {
      var res = requestHttp(host + path, {
        method: 'POST',
        headers: {
          'User-Agent': cfg.userAgent,
          'client-version': cfg.clientVersion,
          'Content-Type': 'application/x-www-form-urlencoded'
        },
        body: 'parameter=' + encodeURIComponent(aesEncrypt(JSON.stringify(bodyObj)))
      });
      if (res.code < 200 || res.code >= 300) abort();
      var outer = aesDecryptJson(res.content);
      if (isPlainObject(outer) && typeof outer.data === 'string') return aesDecryptJson(outer.data);
      return isPlainObject(outer) && outer.data !== undefined ? outer.data : outer;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: '1-hot', type_name: '热门赛事' },
          { type_id: '1-0', type_name: '足球' },
          { type_id: '2-0', type_name: '篮球' }
        ],
        filters: {}
      };
    };
    __drpy.homeVod = function () { return __drpy.category('1-hot', 1, false, {}); };
    __drpy.category = function (tid) {
      var parts = asText(tid).split('-');
      var ballType = parts[0] || '1';
      var hotFlag = parts[1] === 'hot' ? '1' : '0';
      var data = postEncrypted(cfg.sportsPath, { frame: '0', hot: hotFlag, tag: '', type: ballType });
      var rows = Array.isArray(data) ? data : (isPlainObject(data) && Array.isArray(data.list) ? data.list : []);
      var list = rows.map(function (it) {
        if (!isPlainObject(it)) return null;
        var mid = asText(it.match_id || it.id).trim();
        if (!mid) return null;
        var home = asText(it.home_name || it.team_a || '').trim();
        var away = asText(it.away_name || it.team_b || '').trim();
        var league = asText(it.league_name || it.event_name || '').trim();
        return {
          vod_id: asText(it.ball_type || ballType) + '###' + mid,
          vod_name: (league ? ('[' + league + '] ') : '') + (home && away ? (home + ' VS ' + away) : asText(it.title || mid)),
          vod_pic: sanitizePoster(it.home_logo || it.pic, host + '/'),
          vod_remarks: asText(it.match_time || it.m_status || '')
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: list.length || 20, total: list.length, list: list };
    };
    __drpy.search = function () { return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] }; };
    __drpy.detail = function (id) {
      var parts = asText(id).split('###');
      var data = postEncrypted(cfg.detailPath, { ball_type: parts[0] || '1', match_id: parts[1] || parts[0] });
      var lines = isPlainObject(data) && Array.isArray(data.live_line) ? data.live_line : (Array.isArray(data) ? data : []);
      var eps = [];
      lines.forEach(function (ln, idx) {
        if (!isPlainObject(ln)) return;
        var u = asText(ln.url || ln.play_url || ln.live_url).trim();
        if (u && /^https?:\/\//i.test(u)) {
          eps.push(asText(ln.name || ln.title || ('信号' + (idx + 1))).replace(/[$#]/g, ' ') + '$' + u);
        }
      });
      return {
        list: [{
          vod_id: asText(id),
          vod_name: asText((isPlainObject(data) && (data.title || (data.home_name && (data.home_name + ' VS ' + data.away_name)))) || '赛事直播'),
          vod_pic: sanitizePoster(isPlainObject(data) ? data.home_logo : '', host + '/'),
          vod_content: '体育赛事直播',
          vod_play_from: eps.length ? '高清直播' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      return { parse: 0, url: resolveEndpoint(id).url, header: { 'User-Agent': cfg.userAgent } };
    };
  }

  function installAlllive() {
    var base = asText((cfg.ext && (cfg.ext.host || cfg.ext.url)) || cfg.extText || cfg.origin).split(/[|,;\s]+/)[0].replace(/\/+$/, '');
    var huyaUid = '';
    var initialized = false;

    function ensureHuyaUid() {
      if (initialized) return;
      initialized = true;
      try {
        var res = req(cfg.huyaLoginUrl, {
          method: 'POST',
          timeout: 4000,
          headers: { 'Content-Type': 'application/json' },
          body: cfg.huyaLoginBody
        });
        if (res && res.code === 200 && typeof res.content === 'string') {
          var doc = JSON.parse(res.content);
          if (doc && doc.data && doc.data.uid) huyaUid = asText(doc.data.uid);
        }
      } catch (_) {}
      if (!huyaUid) huyaUid = '146229' + String(Math.floor(100000 + Math.random() * 899999));
    }

    function apiGet(path) {
      var res = requestHttp(base + path, { headers: { 'sec-fetch-site': 'same-origin', Accept: 'application/json' } });
      if (res.code < 200 || res.code >= 300) abort();
      var doc;
      try { doc = JSON.parse(res.content); } catch (_) { abort('drpy_source_response'); }
      return isPlainObject(doc) && doc.data !== undefined ? doc.data : doc;
    }

    __drpy.home = function () {
      return {
        class: [
          { type_id: 'huya', type_name: '虎牙' },
          { type_id: 'douyu', type_name: '斗鱼' },
          { type_id: 'bilibili', type_name: '哔哩' }
        ],
        filters: {
          huya: [{ key: 'type', name: '分类', value: [{ n: '网游', v: '1' }, { n: '单机', v: '2' }, { n: '娱乐', v: '8' }, { n: '手游', v: '3' }] }],
          douyu: [{ key: 'type', name: '分类', value: [{ n: '网游竞技', v: 'PCgame' }, { n: '单机热游', v: 'djry' }, { n: '手游休闲', v: 'syxx' }, { n: '娱乐天地', v: 'yl' }] }]
        }
      };
    };
    __drpy.homeVod = function () { return __drpy.category('huya', 1, true, { type: '1' }); };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var platform = asText(tid);
      var sub = asText((extend && extend.type) || (platform === 'douyu' ? 'PCgame' : '1'));
      var path = platform === 'bilibili'
        ? ('/api/bilibili/getRecommendRooms?page=' + page)
        : ('/api/' + encodeURIComponent(platform) + '/getCategoryRooms?id=' + encodeURIComponent(sub) + '&pid=1&page=' + page);
      var data = apiGet(path);
      var rows = isPlainObject(data) && Array.isArray(data.items) ? data.items : (isPlainObject(data) && Array.isArray(data.list) ? data.list : (Array.isArray(data) ? data : []));
      var list = rows.map(function (rm) {
        if (!isPlainObject(rm)) return null;
        var rid = asText(rm.roomId || rm.id).trim();
        var title = asText(rm.title || rm.roomName).trim();
        if (!rid || !title) return null;
        return {
          vod_id: platform + '_' + rid,
          vod_name: title,
          vod_pic: sanitizePoster(rm.cover || rm.pic),
          vod_remarks: asText(rm.userName || rm.online || '')
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 15 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var out = [];
      ['huya', 'douyu'].forEach(function (pf) {
        try {
          var data = apiGet('/api/' + pf + '/searchRooms?keyword=' + encodeURIComponent(kw) + '&page=' + page);
          var rows = isPlainObject(data) && Array.isArray(data.items) ? data.items : (Array.isArray(data) ? data : []);
          rows.forEach(function (rm) {
            if (isPlainObject(rm) && (rm.roomId || rm.id) && rm.title) {
              out.push({
                vod_id: pf + '_' + asText(rm.roomId || rm.id),
                vod_name: '[' + (pf === 'huya' ? '虎牙' : '斗鱼') + '] ' + asText(rm.title),
                vod_pic: sanitizePoster(rm.cover),
                vod_remarks: asText(rm.userName || '')
              });
            }
          });
        } catch (_) {
          globalThis.__drpyUnsupported = null;
        }
      });
      return { page: page, pagecount: 1, limit: out.length || 20, total: out.length, list: out };
    };
    __drpy.detail = function (id) {
      ensureHuyaUid();
      var sep = asText(id).indexOf('_');
      var pf = sep > 0 ? asText(id).slice(0, sep) : 'huya';
      var rid = sep > 0 ? asText(id).slice(sep + 1) : asText(id);
      var data = apiGet('/api/' + encodeURIComponent(pf) + '/getRoomDetail?id=' + encodeURIComponent(rid));
      var huyaQuery = '';
      if (pf === 'huya' && isPlainObject(data) && isPlainObject(data.huya)) {
        try {
          var streamName = asText(data.huya.name);
          var antiCode = asText(data.huya.anti || data.huya.flvAntiCode);
          var params = Object.create(null);
          antiCode.replace(/^\?/, '').split('&').forEach(function (pair) {
            var eq = pair.indexOf('=');
            if (eq > 0) params[pair.slice(0, eq)] = decodeURIComponent(pair.slice(eq + 1));
          });
          if (params.fm) {
            var nowMs = Date.now();
            var wsTime = Math.floor(nowMs / 1000 + 21600).toString(16);
            var seqid = String((Number(huyaUid) || 0) + nowMs * 1000);
            var fmPrefix = b64ToUtf8(params.fm).split('_')[0];
            var ctype = params.ctype || 'huya_live';
            var ss = CryptoJS.MD5(seqid + '|' + ctype + '|100').toString();
            var wsSecret = CryptoJS.MD5([fmPrefix, huyaUid, streamName, ss, wsTime].join('_')).toString();
            huyaQuery = '?wsSecret=' + wsSecret + '&wsTime=' + wsTime + '&seqid=' + seqid + '&ctype=' + ctype + '&ver=1&fs=' + (params.fs || 'bgct') + '&t=100&u=' + huyaUid;
          }
        } catch (_) {}
      }
      var froms = [];
      var groups = [];
      var streams = isPlainObject(data) && Array.isArray(data.stream) ? data.stream : [];
      streams.forEach(function (st, sIdx) {
        if (!isPlainObject(st)) return;
        var stName = asText(st.name || ('清晰度' + (sIdx + 1))).trim();
        var lines = Array.isArray(st.lines) ? st.lines : [];
        var eps = [];
        lines.forEach(function (ln, lIdx) {
          if (!isPlainObject(ln) || !ln.url) return;
          var u = asText(ln.url).trim();
          if (huyaQuery && u.indexOf('wsSecret=') < 0) u = u.split('?')[0] + huyaQuery;
          eps.push(asText(ln.name || ('线路' + (lIdx + 1))).replace(/[$#]/g, ' ') + '$' + u);
        });
        if (eps.length) {
          froms.push(stName);
          groups.push(eps.join('#'));
        }
      });
      return {
        list: [{
          vod_id: asText(id),
          vod_name: asText(isPlainObject(data) ? (data.title || rid) : rid),
          vod_pic: sanitizePoster(isPlainObject(data) ? data.cover : ''),
          vod_actor: asText(isPlainObject(data) ? data.userName : ''),
          vod_content: cleanText(isPlainObject(data) ? (data.introduction || data.title) : ''),
          vod_play_from: froms.join('$$$'),
          vod_play_url: groups.join('$$$')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      var u = asText(id).trim();
      if (u.indexOf('//') === 0) u = 'https:' + u;
      return { parse: 0, url: resolveEndpoint(u).url, header: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36' } };
    };
  }

  function installTingshu275() {
    var base = asText(cfg.defaultHost).replace(/\/+$/, '') + '/';
    var hostLoaded = false;

    function ensureHost() {
      if (hostLoaded) return;
      hostLoaded = true;
      try {
        var res = req(cfg.configUrl, { timeout: 3500, headers: { 'User-Agent': cfg.apiUa } });
        if (res && res.code === 200 && typeof res.content === 'string') {
          var first = res.content.trim().split(/[\r\n\s]+/)[0];
          if (/^https?:\/\//i.test(first)) base = first.replace(/\/+$/, '') + '/';
        }
      } catch (_) {}
    }
    function apiGet(relPath) {
      ensureHost();
      var url = /^https?:\/\//i.test(relPath) ? relPath : (base + relPath.replace(/^\/+/, ''));
      var res = requestHttp(url, { headers: { 'User-Agent': cfg.apiUa } });
      if (res.code < 200 || res.code >= 300) abort();
      return JSON.parse(res.content);
    }

    __drpy.home = function () {
      var cats = [
        ['6', '玄幻奇幻'], ['7', '都市言情'], ['8', '宫斗女频'], ['9', '官场商战'],
        ['10', '武侠仙侠'], ['11', '刑侦推理'], ['12', '探险科幻'], ['13', '重生穿越'],
        ['14', '恐怖惊悚'], ['15', '文学历史'], ['49', '两性情感']
      ];
      return {
        class: cats.map(function (c) { return { type_id: c[0], type_name: c[1] }; }),
        filters: {}
      };
    };
    __drpy.homeVod = function () { return __drpy.category('6', 1, false, {}); };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var cid = asText((extend && extend.cateId) || tid);
      var doc = apiGet('categoryList?size=10&page=' + page + '&categoryId=' + encodeURIComponent(cid));
      var rows = isPlainObject(doc) && isPlainObject(doc.data) && Array.isArray(doc.data.list) ? doc.data.list : [];
      var list = rows.map(function (it) {
        if (!isPlainObject(it) || !it.id || !it.bookTitle) return null;
        return {
          vod_id: asText(it.id),
          vod_name: asText(it.bookTitle),
          vod_pic: sanitizePoster(it.bookImage, base),
          vod_remarks: asText(it.bookAnchor)
        };
      }).filter(Boolean);
      return { page: page, pagecount: list.length >= 10 ? page + 1 : page, limit: 10, total: 999, list: list };
    };
    __drpy.search = function (wd) {
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 10, total: 0, list: [] };
      var doc = apiGet('listen/apphaidao/appSearch?search=' + encodeURIComponent(kw));
      var rows = isPlainObject(doc) && isPlainObject(doc.data) && Array.isArray(doc.data.bookData) ? doc.data.bookData : [];
      var list = rows.map(function (it) {
        if (!isPlainObject(it) || !it.id || !it.bookTitle) return null;
        return {
          vod_id: asText(it.id),
          vod_name: asText(it.bookTitle),
          vod_pic: sanitizePoster(it.bookImage, base),
          vod_remarks: asText(it.bookAnchor)
        };
      }).filter(Boolean);
      return { page: 1, pagecount: 1, limit: list.length || 10, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var bid = asText(id).trim();
      var bDoc = apiGet('book?bookId=' + encodeURIComponent(bid));
      var info = isPlainObject(bDoc) && isPlainObject(bDoc.data) && isPlainObject(bDoc.data.bookData) ? bDoc.data.bookData : {};
      var cDoc = apiGet('chapter?size=9999&page=1&sort=asc&bookId=' + encodeURIComponent(bid));
      var chapters = isPlainObject(cDoc) && isPlainObject(cDoc.data) && Array.isArray(cDoc.data.list) ? cDoc.data.list : [];
      var eps = chapters.map(function (ch, idx) {
        if (!isPlainObject(ch) || !ch.chapterId) return '';
        return asText(ch.title || ('第' + (idx + 1) + '章')).replace(/[$#]/g, ' ') + '$' + asText(ch.chapterId) + '|||' + bid;
      }).filter(Boolean);
      return {
        list: [{
          vod_id: bid,
          vod_name: asText(info.bookTitle || bid),
          vod_pic: sanitizePoster(info.bookImage, base),
          type_name: asText(info.categoryName),
          vod_actor: asText(info.bookAnchor),
          vod_director: asText(info.bookAnchor),
          vod_content: cleanText(info.bookDesc),
          vod_play_from: eps.length ? '直链' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      ensureHost();
      var parts = asText(id).split('|||');
      var ts = String(Date.now());
      var sign = CryptoJS.MD5(ts).toString();
      var doc = apiGet('AppGetChapterUrl2023?timeStamp=' + ts + '&uid=&chapterId=' + encodeURIComponent(parts[0] || '') + '&addItParapet=' + sign + '&bookId=' + encodeURIComponent(parts[1] || ''));
      var src = asText(isPlainObject(doc) ? (doc.src || (isPlainObject(doc.data) ? doc.data.src : '')) : '').trim();
      if (!src) abort('drpy_media_unresolved');
      return { parse: 0, url: resolveEndpoint(src, base).url, header: { 'User-Agent': cfg.playUa } };
    };
  }

  function installYueting() {
    var keyBytes = hexToBytes(cfg.keyHex);
    var sessionUuid = (function () {
      var rnd = new Uint8Array(16);
      crypto.getRandomValues(rnd);
      var h = bytesToHex(rnd);
      return h.slice(0, 8) + '-' + h.slice(8, 12) + '-4' + h.slice(13, 16) + '-a' + h.slice(17, 20) + '-' + h.slice(20, 32);
    })();
    var playHosts = [];

    function rotl(v, shift) { return ((v << shift) | (v >>> (32 - shift))) >>> 0; }
    function loadLe32(buf, off) { return ((buf[off]) | (buf[off + 1] << 8) | (buf[off + 2] << 16) | (buf[off + 3] << 24)) >>> 0; }
    function storeLe32(buf, off, v) {
      buf[off] = v & 0xff;
      buf[off + 1] = (v >>> 8) & 0xff;
      buf[off + 2] = (v >>> 16) & 0xff;
      buf[off + 3] = (v >>> 24) & 0xff;
    }
    function quarterRound(st, a, b, c, d) {
      st[a] = (st[a] + st[b]) >>> 0; st[d] = rotl(st[d] ^ st[a], 16);
      st[c] = (st[c] + st[d]) >>> 0; st[b] = rotl(st[b] ^ st[c], 12);
      st[a] = (st[a] + st[b]) >>> 0; st[d] = rotl(st[d] ^ st[a], 8);
      st[c] = (st[c] + st[d]) >>> 0; st[b] = rotl(st[b] ^ st[c], 7);
    }
    function deriveHChaCha20(key32, nonce16) {
      var st = new Uint32Array([
        0x61707865, 0x3320646e, 0x79622d32, 0x6b206574,
        loadLe32(key32, 0), loadLe32(key32, 4), loadLe32(key32, 8), loadLe32(key32, 12),
        loadLe32(key32, 16), loadLe32(key32, 20), loadLe32(key32, 24), loadLe32(key32, 28),
        loadLe32(nonce16, 0), loadLe32(nonce16, 4), loadLe32(nonce16, 8), loadLe32(nonce16, 12)
      ]);
      for (var r = 0; r < 10; r++) {
        quarterRound(st, 0, 4, 8, 12); quarterRound(st, 1, 5, 9, 13); quarterRound(st, 2, 6, 10, 14); quarterRound(st, 3, 7, 11, 15);
        quarterRound(st, 0, 5, 10, 15); quarterRound(st, 1, 6, 11, 12); quarterRound(st, 2, 7, 8, 13); quarterRound(st, 3, 4, 9, 14);
      }
      var subKey = new Uint8Array(32);
      storeLe32(subKey, 0, st[0]); storeLe32(subKey, 4, st[1]); storeLe32(subKey, 8, st[2]); storeLe32(subKey, 12, st[3]);
      storeLe32(subKey, 16, st[12]); storeLe32(subKey, 20, st[13]); storeLe32(subKey, 24, st[14]); storeLe32(subKey, 28, st[15]);
      return subKey;
    }

    function decryptXChaChaPayload(hexPayload) {
      var raw = hexToBytes(hexPayload);
      if (raw.length < 41) abort('drpy_crypto_invalid');
      var nonce24 = raw.subarray(1, 25);
      var ct = raw.subarray(25, raw.length - 16);
      var tag = raw.subarray(raw.length - 16);
      var subKey = deriveHChaCha20(keyBytes, nonce24.subarray(0, 16));
      var ietfNonce = new Uint8Array(12);
      ietfNonce.set(nonce24.subarray(16, 24), 4);
      var dec = nodeCipher('decrypt', 'chacha20-poly1305', bytesToB64(subKey), bytesToB64(ietfNonce), bytesToB64(ct), bytesToB64(tag));
      return JSON.parse(b64ToUtf8(dec.data));
    }

    function encryptGcmPayload(jsonText) {
      var iv = new Uint8Array(12);
      crypto.getRandomValues(iv);
      var enc = nodeCipher('encrypt', 'aes-256-gcm', bytesToB64(keyBytes), bytesToB64(iv), utf8ToB64(jsonText), '');
      var ct = b64ToBytes(enc.data);
      var tag = b64ToBytes(enc.tag);
      var packet = new Uint8Array(1 + 12 + ct.length + tag.length);
      packet[0] = 1;
      packet.set(iv, 1);
      packet.set(ct, 13);
      packet.set(tag, 13 + ct.length);
      return bytesToHex(packet);
    }

    function getDecryptedJson(url) {
      var res = requestHttp(url, { headers: { 'User-Agent': cfg.apiUa } });
      if (res.code < 200 || res.code >= 300) abort();
      var outer = JSON.parse(res.content);
      return outer && outer.payload ? decryptXChaChaPayload(outer.payload) : outer;
    }

    function mapCards(rows) {
      if (!Array.isArray(rows)) return [];
      return rows.map(function (it) {
        if (!isPlainObject(it) || !it.id || !it.title) return null;
        return {
          vod_id: asText(it.id),
          vod_name: asText(it.title),
          vod_pic: sanitizePoster(it.cover_url),
          vod_remarks: asText(it.teller || '')
        };
      }).filter(Boolean);
    }

    function ensurePlayHosts() {
      if (playHosts.length) return;
      var candidates = [cfg.headUrl1, cfg.headUrl2].filter(Boolean);
      for (var i = 0; i < candidates.length; i++) {
        try {
          var res = req(candidates[i], { timeout: 4000, buffer: 2, headers: { 'User-Agent': cfg.browserUa } });
          if (res && res.code === 200 && typeof res.content === 'string') {
            var buf = b64ToBytes(res.content);
            if (buf.length > 64 && ((buf.length - 48) % 16) === 0) {
              var ct = buf.subarray(0, buf.length - 48);
              var key = buf.subarray(buf.length - 48, buf.length - 16);
              var iv = buf.subarray(buf.length - 16);
              var dec = nodeCipher('decrypt', 'aes-256-cbc', bytesToB64(key), bytesToB64(iv), bytesToB64(ct), '');
              var outer = JSON.parse(b64ToUtf8(dec.data));
              var inner = outer && outer.signed_payload ? JSON.parse(b64ToUtf8(outer.signed_payload)) : outer;
              if (inner && Array.isArray(inner.api_hosts)) {
                inner.api_hosts.forEach(function (h) {
                  if (typeof h === 'string' && /^https:\/\//i.test(h)) playHosts.push(h.replace(/\/+$/, ''));
                });
                if (playHosts.length) break;
              }
            }
          }
        } catch (_) {}
      }
      if (!playHosts.length) playHosts = [cfg.fallbackApi1, cfg.fallbackApi2].filter(Boolean);
    }

    __drpy.home = function () {
      var filters = {};
      try { filters = JSON.parse(cfg.filtersJson); } catch (_) {}
      return {
        class: [
          { type_id: '2', type_name: '小说' },
          { type_id: '1', type_name: '评书' }
        ],
        filters: filters
      };
    };
    __drpy.homeVod = function () { return __drpy.category('2', 1, true, {}); };
    __drpy.category = function (tid, pg, filter, extend) {
      var page = Math.max(1, Number(pg) || 1);
      var cls = asText((extend && (extend.class || extend.cateId)) || '').trim();
      var path = cls
        ? ('/categories/' + encodeURIComponent(cls) + '/comprehensive/p' + page)
        : ('/types/' + encodeURIComponent(asText(tid)) + '/comprehensive/p' + page);
      var data = getDecryptedJson(cfg.jsonBase + path);
      var list = mapCards(isPlainObject(data) ? data.data : []);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: 999, list: list };
    };
    __drpy.search = function (wd, quick, pg) {
      var page = Math.max(1, Number(pg) || 1);
      var kw = asText(wd).trim();
      if (!kw) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] };
      var encPayload = encryptGcmPayload(JSON.stringify({ keyword: kw, page: page }));
      var res = requestHttp(cfg.searchUrl, {
        method: 'POST',
        headers: { 'User-Agent': cfg.apiUa, 'Content-Type': 'application/json' },
        body: JSON.stringify({ payload: encPayload })
      });
      if (res.code < 200 || res.code >= 300) abort();
      var outer = JSON.parse(res.content);
      var data = outer && outer.payload ? decryptXChaChaPayload(outer.payload) : outer;
      var list = mapCards(isPlainObject(data) ? data.results : []);
      return { page: page, pagecount: list.length >= 20 ? page + 1 : page, limit: 20, total: list.length, list: list };
    };
    __drpy.detail = function (id) {
      var aid = asText(id).trim();
      var info = getDecryptedJson(cfg.albumInfoUrl + encodeURIComponent(aid));
      var chData = getDecryptedJson(cfg.albumChaptersUrl + encodeURIComponent(aid));
      var chapters = isPlainObject(chData) && Array.isArray(chData.chapters) ? chData.chapters : [];
      var eps = chapters.map(function (ch, idx) {
        if (!isPlainObject(ch)) return '';
        var cIdx = ch.index !== undefined ? asText(ch.index) : String(idx + 1);
        return asText(ch.title || ('第' + (idx + 1) + '集')).replace(/[$#]/g, ' ') + '$' + aid + '|||' + cIdx;
      }).filter(Boolean);
      return {
        list: [{
          vod_id: aid,
          vod_name: asText((isPlainObject(info) && info.title) || aid),
          vod_pic: sanitizePoster(isPlainObject(info) ? info.cover_url : ''),
          type_name: asText(isPlainObject(info) ? info.cat : ''),
          vod_actor: asText(isPlainObject(info) ? info.teller : ''),
          vod_director: asText(isPlainObject(info) ? info.author : ''),
          vod_content: cleanText(isPlainObject(info) ? (info.intro || info.desc || info.title) : ''),
          vod_play_from: eps.length ? '听听' : '',
          vod_play_url: eps.join('#')
        }]
      };
    };
    __drpy.play = function (flag, id) {
      ensurePlayHosts();
      var parts = asText(id).split('|||');
      if (parts.length < 2) abort('drpy_invalid_id');
      var bodyStr = JSON.stringify({ album_id: parts[0], chapter_idx: parseInt(parts[1], 10) || 1 });
      for (var i = 0; i < playHosts.length; i++) {
        try {
          var res = req(playHosts[i] + '/h5/listening/play', {
            method: 'POST',
            timeout: 8000,
            headers: {
              'User-Agent': cfg.browserUa,
              'Content-Type': 'application/json',
              Origin: cfg.origin,
              Referer: cfg.referer,
              'X-Listening-Session': sessionUuid,
              'X-Listening-Timezone': 'Asia/Shanghai'
            },
            body: bodyStr
          });
          if (res && res.code >= 200 && res.code < 300 && typeof res.content === 'string') {
            var doc = JSON.parse(res.content);
            var inner = doc && doc.payload ? decryptXChaChaPayload(doc.payload) : doc;
            var playUrl = asText(isPlainObject(inner) ? (inner.play_url || (isPlainObject(inner.data) ? inner.data.play_url : '')) : '').trim();
            if (playUrl) {
              return { parse: 0, url: resolveEndpoint(playUrl).url, header: { 'User-Agent': cfg.browserUa, Referer: cfg.referer } };
            }
          }
        } catch (_) {}
      }
      abort('drpy_media_unresolved');
    };
  }

  var registry = {
    'kanqiu-v1': installKanqiu,
    'doubao-v1': installDoubao,
    'livegz-v1': installLiveGz,
    'alllive-v1': installAlllive,
    'tingshu275-v1': installTingshu275,
    'yueting-v1': installYueting
  };
  var installer = registry[cfg.adapter];
  if (!installer) abort('drpy_source_unavailable');
  installer();
}

module.exports = function ftyLiveRule(config) {
  if (!config || !SUPPORTED_LIVE_ADAPTERS.includes(config.adapter) || !/^https?:\/\//.test(config.origin)) {
    throw Error('endpoint configuration required');
  }
  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule={title:' + JSON.stringify(config.adapter) + ',host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:10000,预处理:"js:rule._install();",_install:' + installLiveRuntime.toString() + '};';
};
