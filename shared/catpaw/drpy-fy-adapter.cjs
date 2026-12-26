// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { normalizeConfig } = require('./drpy-fy-extractor.cjs');

/**
 * Installs FY catalog, detail, parser, and image-verification handlers onto __drpy.
 */
function registerFyHandlers() {
  var playCache = Object.create(null);
  var activeChallenge = null;
  var cookieJar = local.get('fy-v1', 'cookies') || [];
  if (!Array.isArray(cookieJar)) cookieJar = [];

  var topCategories = [
    ['/label/qq', '腾讯VIP精选'],
    ['/label/bli', 'B站VIP精选'],
    ['/label/youku', '优酷VIP精选'],
    ['5', '短剧'],
    ['2', '电视剧'],
    ['1', '电影'],
    ['4', '动漫'],
    ['3', '综艺']
  ];

  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }

  function asText(val) {
    return val == null ? '' : String(val);
  }

  function parseTargetUrl(raw, baseUrl) {
    if (typeof raw !== 'string' || !raw || raw.length > 8192 || /[\x00-\x20\x7f\\]/.test(raw)) {
      abort('drpy_media_protocol');
    }
    var joined = joinUrl(baseUrl || cfg.origin + '/', raw);
    var m = /^(https?):\/\/([^/?#@]+)([^?#]*)(?:[?#]|$)/i.exec(joined);
    if (!m) abort('drpy_media_protocol');
    return {
      value: joined,
      origin: m[1].toLowerCase() + '://' + m[2].toLowerCase(),
      host: m[2].toLowerCase().replace(/:\d+$/, ''),
      path: m[3] || '/',
      secure: m[1].toLowerCase() === 'https'
    };
  }

  function readHeader(hdrs, lowerName) {
    var k = Object.keys(hdrs || {}).find(function (key) { return key.toLowerCase() === lowerName; });
    return k ? asText(hdrs[k]) : '';
  }

  function isCookieValid(ck) {
    return Boolean(
      ck &&
      typeof ck.owner === 'string' &&
      /^https?:\/\/[^/?#@\s]+$/.test(ck.owner) &&
      typeof ck.secure === 'boolean' &&
      typeof ck.name === 'string' &&
      /^[!#$%&'*+.^_`|~0-9a-z-]+$/i.test(ck.name) &&
      typeof ck.value === 'string' &&
      ck.value.length <= 8192 &&
      !/[\x00-\x20\x7f;,]/.test(ck.value) &&
      typeof ck.path === 'string' &&
      ck.path.startsWith('/') &&
      ck.path.length <= 8192 &&
      !/[\x00-\x1f\x7f]/.test(ck.path) &&
      (ck.expires === null || (typeof ck.expires === 'number' && Number.isFinite(ck.expires) && ck.expires > Date.now()))
    );
  }

  function storeResponseCookies(target, hdrs) {
    var before = JSON.stringify(cookieJar);
    cookieJar = cookieJar.filter(isCookieValid);
    readHeader(hdrs, 'set-cookie')
      .split(/\r?\n|,(?=\s*[^;,=\s]+\s*=)/)
      .forEach(function (field) {
        var segs = field.split(';');
        var head = segs.shift();
        var eq = head.indexOf('=');
        if (eq < 1) return;
        var ck = {
          owner: target.origin,
          name: head.slice(0, eq).trim(),
          value: head.slice(eq + 1).trim(),
          path: target.path.slice(0, target.path.lastIndexOf('/')) || '/',
          secure: false,
          expires: null
        };
        var domain = '';
        var maxAge = null;
        segs.forEach(function (attr) {
          var kv = attr.trim().split('=');
          var ak = kv.shift().toLowerCase();
          var av = kv.join('=').trim();
          if (ak === 'domain') domain = av.replace(/^\./, '').toLowerCase();
          else if (ak === 'path' && av.startsWith('/')) ck.path = av;
          else if (ak === 'secure') ck.secure = true;
          else if (ak === 'max-age' && /^-?\d+$/.test(av)) maxAge = Number(av);
          else if (ak === 'expires') {
            var ts = Date.parse(av);
            if (Number.isFinite(ts)) ck.expires = ts;
          }
        });
        if (domain && domain !== target.host && !target.host.endsWith('.' + domain)) return;
        if (ck.secure && !target.secure) return;
        if (maxAge !== null) ck.expires = maxAge <= 0 ? 0 : Date.now() + Math.min(maxAge, 31536000) * 1000;
        if (!/^[!#$%&'*+.^_`|~0-9a-z-]+$/i.test(ck.name) || /[\x00-\x20\x7f;,]/.test(ck.value) || ck.value.length > 8192) return;
        cookieJar = cookieJar.filter(function (prev) {
          return prev.owner !== ck.owner || prev.path !== ck.path || prev.name !== ck.name;
        });
        if (isCookieValid(ck)) cookieJar.push(ck);
      });
    cookieJar = cookieJar.slice(-64);
    if (JSON.stringify(cookieJar).length > 96 * 1024) abort('drpy_storage_limit');
    if (JSON.stringify(cookieJar) !== before) local.set('fy-v1', 'cookies', cookieJar);
  }

  function performRequest(rawUrl, options) {
    var target = parseTargetUrl(rawUrl);
    var opts = options || {};
    var headers = Object.assign(
      {
        'User-Agent': cfg.userAgent,
        Accept: 'text/html,application/json,*/*',
        'Accept-Language': 'zh-CN,zh;q=0.9'
      },
      opts.headers || {}
    );
    var matched = cookieJar
      .filter(function (c) {
        return isCookieValid(c) &&
          c.owner === target.origin &&
          (!c.secure || target.secure) &&
          (target.path === c.path || target.path.startsWith(c.path.endsWith('/') ? c.path : c.path + '/'));
      })
      .sort(function (a, b) { return b.path.length - a.path.length; });
    if (matched.length) {
      headers.Cookie = matched.map(function (c) { return c.name + '=' + c.value; }).join('; ');
    }
    var reqOpts = Object.assign({}, opts, { headers: headers, timeout: 8000, redirect: 0 });
    delete reqOpts.redirected;

    var resp;
    try {
      resp = req(target.value, reqOpts);
    } catch (_) {
      abort();
    }
    if (!resp || typeof resp.content !== 'string') abort();
    storeResponseCookies(target, resp.headers);

    if ([301, 302, 303, 307, 308].includes(resp.code)) {
      if (opts.redirected || opts.method === 'POST') abort();
      var next = parseTargetUrl(readHeader(resp.headers, 'location'), target.value);
      if (next.origin !== target.origin) abort();
      return performRequest(next.value, Object.assign({}, opts, { redirected: true }));
    }
    if (resp.code < 200 || resp.code >= 300) abort();
    return resp;
  }

  function isChallengePage(html) {
    if (/(?:public-list-exp|search-box|slide-info-title|player_aaaa\s*=)/.test(html)) return false;
    return /(?:系统安全验证|SafeLineChallenge|Checking your browser)/i.test(html) ||
      (/(?:captcha\.php|name\s*=\s*["'](?:check|verify)["'])/i.test(html) && /(?:验证码|人机验证)/.test(html));
  }

  function fetchHtml(rawUrl) {
    var target = parseTargetUrl(rawUrl);
    var html = performRequest(target.value).content;
    if (isChallengePage(html)) {
      local.set('fy-v1', 'verificationReferer', target.origin === cfg.origin ? target.value : cfg.origin + '/');
      abort('drpy_verification_required');
    }
    return html;
  }

  function loadDom(html) {
    return DRPYDeps.cheerio.load(html, { xml: { xmlMode: false, decodeEntities: true } }, false);
  }

  function flattenText(selection) {
    var pieces = [];
    var stack = selection.toArray().reverse();
    while (stack.length) {
      var node = stack.pop();
      if (node.type === 'text') {
        var trimmed = node.data.trim();
        if (trimmed) pieces.push(trimmed);
      } else if (!['comment', 'script', 'style'].includes(node.type)) {
        var kids = node.children || [];
        for (var i = kids.length - 1; i >= 0; i--) stack.push(kids[i]);
      }
    }
    return pieces.join(' ');
  }

  function sanitizePoster(raw) {
    if (!raw) return '';
    var savedFlag = globalThis.__drpyUnsupported;
    try {
      return parseTargetUrl(raw.replace(/&amp;/g, '&')).value;
    } catch (_) {
      globalThis.__drpyUnsupported = savedFlag;
      return '';
    }
  }

  function parseCatalogCards(html, isSearch) {
    var $ = loadDom(html);
    var seen = Object.create(null);
    var items = [];
    var cards = isSearch ? $('.search-box') : $('a.public-list-exp');
    if (isSearch && !cards.length) cards = $('.public-list-box');
    cards.each(function (_, el) {
      var box = $(el);
      var anchor = isSearch ? box.find('.thumb-txt a').first() : box;
      if (isSearch && !anchor.length) anchor = box.find('a').first();
      var m = /\/detail\/(\d+)\.html/.exec(anchor.attr('href') || '');
      if (!m || seen[m[1]]) return;
      seen[m[1]] = true;
      var img = isSearch ? box.find('.left img').first() : box.find('img').first();
      if (!img.length) img = box.find('img').first();
      var title = anchor.attr('title') || (isSearch ? anchor.text().trim() : img.attr('alt')) || '';
      var badge = box.find(isSearch ? '.public-list-prb' : '.ft2').first();
      if (!badge.length) badge = box.find(isSearch ? '.ft2' : '.public-list-prb').first();
      var entry = {
        vod_id: m[1],
        vod_name: title.trim() || '未知影片',
        vod_pic: sanitizePoster(img.attr('data-src') || (isSearch ? img.attr('src') : '') || ''),
        vod_remarks: badge.text().trim()
      };
      if (!isSearch) entry.vod_year = box.find('.public-prt').eq(1).text().trim();
      items.push(entry);
    });
    return items;
  }

  function makeOptionList(pipeSeparated, defaultVal) {
    return [{ n: '全部', v: defaultVal || '' }].concat(
      pipeSeparated.split('|').filter(Boolean).map(function (label) { return { n: label, v: label }; })
    );
  }

  var yearOptions = [{ n: '全部', v: '' }];
  for (var y = 2026; y > 2003; y--) yearOptions.push({ n: String(y), v: String(y) });

  var sharedFilters = {
    area: makeOptionList('大陆|香港|台湾|美国|韩国|日本|泰国|新加坡|马来西亚|印度|英国|法国|加拿大|西班牙|俄罗斯|其它'),
    year: yearOptions,
    lang: makeOptionList('国语|英语|粤语|闽南语|韩语|日语|法语|德语|其它'),
    letter: makeOptionList('ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').join('|') + '|0-9'),
    orderBy: [{ n: '时间', v: 'time' }, { n: '人气', v: 'hits' }, { n: '评分', v: 'score' }]
  };

  var genreLists = {
    '2': '古装|战争|青春偶像|喜剧|家庭|犯罪|动作|奇幻|剧情|历史|经典|乡村|情景|商战|网剧|其他',
    '1': '喜剧|爱情|恐怖|动作|科幻|剧情|战争|警匪|犯罪|动画|奇幻|武侠|冒险|枪战|悬疑|惊悚|经典|青春|文艺|微电影|古装|历史|运动|农村|儿童|网络电影',
    '4': '情感|科幻|热血|推理|搞笑|冒险|奇幻|战斗|校园|萝莉|治愈|原创|亲子|益智|励志|其他',
    '3': '选秀|情感|访谈|播报|音乐|美食|旅游|搞笑|游戏|亲子|其它'
  };

  var subtypeLists = {
    '2': [['国产剧', '13'], ['日韩剧', '15'], ['海外剧', '16']],
    '1': [['动作片', '6'], ['喜剧片', '7'], ['恐怖片', '8'], ['科幻片', '9'], ['爱情片', '10'], ['剧情片', '11']],
    '4': [['国产动漫', '25'], ['日韩动漫', '26']],
    '3': [['大陆综艺', '21'], ['日韩综艺', '22']]
  };

  var filterTable = {};
  var filterLabels = {
    type: '类型', class: '剧情', area: '地区', year: '年份', lang: '语言', letter: '字母', orderBy: '排序'
  };
  Object.keys(subtypeLists).forEach(function (cid) {
    var groups = Object.assign(
      {
        type: [{ n: '全部', v: cid }].concat(subtypeLists[cid].map(function (p) { return { n: p[0], v: p[1] }; })),
        class: makeOptionList(genreLists[cid])
      },
      sharedFilters
    );
    filterTable[cid] = Object.keys(groups).map(function (k) {
      return { key: k, name: filterLabels[k], value: groups[k] };
    });
  });
  filterTable['5'] = ['year', 'letter'].map(function (k) {
    return { key: k, name: filterLabels[k], value: sharedFilters[k] };
  });

  __drpy.home = function () {
    return {
      class: topCategories.map(function (c) { return { type_id: c[0], type_name: c[1] }; }),
      filters: filterTable
    };
  };

  __drpy.homeVod = function () {
    return { list: parseCatalogCards(fetchHtml(cfg.origin + '/'), false) };
  };

  __drpy.category = function (tid, page, _filter, extend) {
    if (!topCategories.some(function (c) { return c[0] === tid; })) abort('drpy_unsupported_category');
    var ext = extend || {};
    var allowedByField = Object.create(null);
    (filterTable[tid] || []).forEach(function (g) { allowedByField[g.key] = g.value; });
    Object.keys(ext).forEach(function (k) {
      if (!Array.isArray(allowedByField[k]) || !allowedByField[k].some(function (opt) { return opt.v === asText(ext[k]); })) {
        abort('drpy_unsupported_filter');
      }
    });
    var route = tid.startsWith('/label')
      ? tid + '/page/' + page + '.html'
      : '/cupfox-list/' + [
          ext.type || tid, ext.area || '', '', ext.class || '', ext.lang || '',
          ext.letter || '', ext.orderBy || '', '', page, '', '', ext.year || ''
        ].map(function (v) { return encodeURIComponent(v); }).join('-') + '.html';
    var html = fetchHtml(parseTargetUrl(route).value);
    var items = parseCatalogCards(html, false);
    var pageMatch = /\d+\/(\d+)页/.exec(html);
    var isLabel = tid.startsWith('/label');
    var lastPage = isLabel ? (items.length < 24 ? page : page + 2) : (pageMatch ? Number(pageMatch[1]) : page);
    var limit = isLabel ? 24 : 36;
    return {
      list: items,
      page: page,
      pagecount: Math.max(page, lastPage),
      limit: limit,
      total: lastPage * limit
    };
  };

  __drpy.search = function (keyword, _quick, page) {
    if (page >= 2) return { list: [], page: page, pagecount: 1, limit: 36, total: 0 };
    var term = keyword;
    try { term = decodeURIComponent(term); } catch (_) {}
    var items = parseCatalogCards(
      fetchHtml(cfg.origin + '/cupfox-search/-------------.html?wd=' + encodeURIComponent(term)),
      true
    );
    return { list: items, page: page, pagecount: 1, limit: 36, total: items.length };
  };

  __drpy.detail = function (rawId) {
    var vodId = asText(rawId).split(',')[0].trim();
    if (!/^\d+$/.test(vodId)) abort('drpy_invalid_id');
    var $ = loadDom(fetchHtml(cfg.origin + '/detail/' + vodId + '.html'));

    var tabLines = [];
    var tabs = $('.anthology-tab .swiper-slide:not(.swiper-slide-duplicate)');
    if (!tabs.length) tabs = $('.anthology-tab .swiper-slide');
    tabs.each(function (_, el) {
      var node = $(el);
      var label = flattenText(node).replace(/[#\s]+/g, ' ').trim();
      var idxMatch = /^(\d+)\s*\//.exec(node.attr('aria-label') || '');
      if (label && label.length < 20) {
        tabLines.push({ name: label, source: idxMatch ? idxMatch[1] : null });
      }
    });
    if (!tabLines.length) tabLines.push({ name: '默认线路', source: null });

    var boxes = [];
    $('.anthology-list-box').each(function (_, el) {
      var eps = [];
      var srcNum = null;
      $(el).find('a').each(function (_, aEl) {
        var a = $(aEl);
        var epTitle = a.text().trim();
        var m = /\/play\/(.*?)\.html/.exec(a.attr('href') || '');
        if (epTitle && m) {
          eps.push(epTitle + '$' + m[1]);
          if (srcNum === null) srcNum = m[1].split('-')[1] || null;
        }
      });
      if (eps.length) boxes.push({ source: srcNum, episodes: eps.reverse() });
    });

    var usedIdx = Object.create(null);
    var outNames = [];
    var outGroups = [];
    var dedupKey = Object.create(null);
    tabLines.forEach(function (line, i) {
      var pick = line.source
        ? boxes.findIndex(function (b, idx) { return !usedIdx[idx] && b.source === line.source; })
        : -1;
      if (pick < 0) {
        pick = i < boxes.length && !usedIdx[i]
          ? i
          : boxes.findIndex(function (_, idx) { return !usedIdx[idx]; });
      }
      var eps = pick < 0 ? [] : boxes[pick].episodes;
      if (pick >= 0) usedIdx[pick] = true;
      var sig = JSON.stringify([line.name, eps.length]);
      if (!dedupKey[sig]) {
        dedupKey[sig] = true;
        outNames.push(line.name);
        outGroups.push(eps.join('#'));
      }
    });

    var metaRows = $('.detail-info .slide-info');
    return {
      list: [{
        vod_id: vodId,
        vod_name: $('h3.slide-info-title').first().text().trim(),
        vod_pic: sanitizePoster($('img.lazy').first().attr('data-src') || ''),
        vod_actor: metaRows.eq(2).text().replace(/演员：\s*/g, '').trim(),
        vod_remarks: metaRows.eq(4).text().replace(/连载\s*:\s*/g, '').trim(),
        vod_content: flattenText($('#height_limit').first()),
        vod_play_from: outNames.join('$$$'),
        vod_play_url: outGroups.join('$$$')
      }]
    };
  };

  function extractPlayerJson(html) {
    var m = /(?:var\s+)?player_aaaa\s*=\s*/.exec(html);
    if (!m) abort('drpy_media_unresolved');
    var start = m.index + m[0].length;
    if (html[start] !== '{') abort('drpy_media_unresolved');
    var depth = 0;
    var inStr = false;
    var esc = false;
    var end = -1;
    var limit = Math.min(html.length, start + 65536);
    for (var i = start; i < limit; i++) {
      var ch = html[i];
      if (inStr) {
        if (esc) esc = false;
        else if (ch === '\\') esc = true;
        else if (ch === '"') inStr = false;
      } else if (ch === '"') {
        inStr = true;
      } else if (ch === '{') {
        depth++;
      } else if (ch === '}' && --depth === 0) {
        end = i + 1;
        break;
      }
    }
    if (end < 0) abort('drpy_media_unresolved');
    var rawObj = html.slice(start, end);
    var parsed;
    try {
      parsed = JSON.parse(rawObj);
    } catch (_) {
      try {
        parsed = JSON.parse(rawObj.replace(/([{,]\s*)([A-Za-z0-9_]+)\s*:/g, '$1"$2":'));
      } catch (_) {
        abort('drpy_media_unresolved');
      }
    }
    if (!parsed || typeof parsed.url !== 'string' || !parsed.url || parsed.url.length > 8192) {
      abort('drpy_media_unresolved');
    }
    return parsed;
  }

  function resolveViaParser(rawMedia, parserApi) {
    var target = parseTargetUrl(parserApi);
    var playerPage = performRequest(target.origin + '/player/?url=' + encodeURIComponent(rawMedia), {
      headers: { Referer: cfg.origin + '/' }
    }).content;
    var tokenMatch =
      /data-te=["']([^"']+)["']/.exec(playerPage) ||
      /data-token=["']([^"']+)["']/.exec(playerPage) ||
      /\btoken["']?\s*[:=]\s*["']([^"']+)/.exec(playerPage);
    if (!tokenMatch || tokenMatch[1].length > 2048) return null;

    var respBody = performRequest(parserApi, {
      method: 'POST',
      data: 'url=' + encodeURIComponent(rawMedia) + '&token=' + encodeURIComponent(tokenMatch[1]),
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
        Referer: target.origin + '/player/',
        'X-Requested-With': 'XMLHttpRequest'
      }
    }).content;

    var resolved = '';
    try {
      var doc = JSON.parse(respBody);
      resolved = doc.url || (typeof doc.data === 'string' ? doc.data : doc.data && doc.data.url) || '';
    } catch (_) {
      var urlMatch = /https?:\/\/[^\s"'<>]+\.(?:m3u8|mp4)[^\s"'<>]*/.exec(respBody);
      resolved = urlMatch ? urlMatch[0] : '';
    }
    return typeof resolved === 'string' && resolved ? parseTargetUrl(resolved).value : null;
  }

  __drpy.play = function (flag, epId) {
    var cacheKey = JSON.stringify([flag, epId]);
    var cached = playCache[cacheKey];
    if (cached && cached.until > Date.now()) return cached.value;

    if (!/^\d+(?:-\d+){2}$/.test(epId) && !/^https?:\/\//i.test(epId)) abort('drpy_invalid_id');
    var pageUrl = /^https?:\/\//i.test(epId) ? epId : cfg.origin + '/play/' + epId + '.html';
    var info = extractPlayerJson(fetchHtml(pageUrl));

    var finalUrl = '';
    if (/^https?:\/\//i.test(info.url) && /\.(?:m3u8|mp4)$/i.test(parseTargetUrl(info.url).path)) {
      finalUrl = parseTargetUrl(info.url).value;
    } else {
      var preferred = cfg.parserMap[info.from] || cfg.parsers[/4k|jd/i.test(flag) ? 1 : 0];
      var order = [preferred].concat(cfg.parsers.filter(function (u) { return u !== preferred; }));
      for (var i = 0; i < order.length && !finalUrl; i++) {
        try {
          finalUrl = resolveViaParser(info.url, order[i]);
        } catch (err) {
          if (globalThis.__drpyUnsupported === 'drpy_verification_required') throw err;
          globalThis.__drpyUnsupported = null;
        }
      }
    }
    if (!finalUrl) abort('drpy_media_unresolved');

    var result = { parse: 0, url: finalUrl, header: { 'User-Agent': cfg.userAgent } };
    var keys = Object.keys(playCache);
    if (keys.length >= 128) delete playCache[keys[0]];
    playCache[cacheKey] = { value: result, until: Date.now() + 300000 };
    return result;
  };

  __drpy.action = function (raw) {
    var reqData;
    try {
      reqData = JSON.parse(raw);
    } catch (_) {
      abort('drpy_action_invalid');
    }
    if (!reqData || reqData.type !== 'verification') abort('drpy_action_invalid');

    if (reqData.operation === 'challenge') {
      var ref = local.get('fy-v1', 'verificationReferer') || cfg.origin + '/';
      if (parseTargetUrl(ref).origin !== cfg.origin) abort('drpy_action_invalid');
      var imgResp = performRequest(cfg.origin + '/captcha.php?type=code&r=' + Date.now(), {
        buffer: 2,
        headers: { Referer: ref }
      });
      var mime = readHeader(imgResp.headers, 'content-type').split(';')[0].trim().toLowerCase();
      if (
        !['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(mime) ||
        imgResp.content.length > 350000 ||
        !/^[A-Za-z0-9+/]+={0,2}$/.test(imgResp.content)
      ) {
        abort('drpy_verification_unavailable');
      }
      activeChallenge = {
        id: Date.now().toString(36) + Math.random().toString(36).slice(2),
        referer: ref,
        until: Date.now() + 180000
      };
      return { type: 'image', id: activeChallenge.id, mime: mime, imageBase64: imgResp.content };
    }

    if (reqData.operation === 'submit') {
      if (
        !activeChallenge ||
        activeChallenge.id !== reqData.id ||
        activeChallenge.until < Date.now() ||
        typeof reqData.code !== 'string' ||
        !/^[A-Za-z0-9]{4,6}$/.test(reqData.code)
      ) {
        abort('drpy_action_invalid');
      }
      var body = performRequest(cfg.origin + '/captcha.php?type=verify', {
        method: 'POST',
        data: 'check=' + encodeURIComponent(reqData.code),
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
          Referer: activeChallenge.referer,
          Origin: cfg.origin,
          'x-requested-with': 'com.hiker.youtoo'
        }
      }).content;
      var ok = /验证成功/.test(body);
      try {
        ok = ok || JSON.parse(body).code === 1;
      } catch (_) {}
      if (ok) {
        activeChallenge = null;
        local.delete('fy-v1', 'verificationReferer');
      }
      return { verified: ok };
    }

    abort('drpy_action_invalid');
  };
}

module.exports = function fyRule(config) {
  const cfg = normalizeConfig(config);
  return (
    'var cfg=' +
    JSON.stringify(cfg) +
    ';\nvar rule={title:"FY",host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:1,timeout:8000,预处理:"js:rule._install();",_install:' +
    registerFyHandlers.toString() +
    '};'
  );
};
