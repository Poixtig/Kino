// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { normalizeConfig } = require('./drpy-t4-extractor.cjs');

/**
 * Installs isolated T4/CMS v1/v4 spider handlers onto __drpy inside the worker VM.
 */
function registerT4Handlers() {
  var homeSnapshot = null;

  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }

  function isPlainMap(val) {
    return Boolean(val) && typeof val === 'object' && !Array.isArray(val);
  }

  function asText(val) {
    return val === undefined || val === null ? '' : String(val);
  }

  function resolveHttpTarget(raw, baseUrl) {
    if (typeof raw !== 'string' || !raw || /[\x00-\x20\x7f\\]/.test(raw)) {
      abort('drpy_media_protocol');
    }
    var resolved;
    try {
      resolved = joinUrl(baseUrl || cfg.api, raw);
    } catch (_) {
      abort('drpy_media_protocol');
    }
    var parts = /^(https?):\/\/([^/?#]+)([^#]*)$/i.exec(resolved);
    if (!parts || parts[2].indexOf('@') !== -1) {
      abort('drpy_media_protocol');
    }
    return {
      url: resolved,
      origin: parts[1].toLowerCase() + '://' + parts[2].toLowerCase()
    };
  }

  function appendQueryParams(endpointUrl, additions) {
    var qIdx = endpointUrl.indexOf('?');
    var stem = qIdx < 0 ? endpointUrl : endpointUrl.slice(0, qIdx);
    var rawPairs = (qIdx < 0 ? '' : endpointUrl.slice(qIdx + 1)).split('&').filter(Boolean);
    var kept = rawPairs.filter(function (entry) {
      var decodedKey;
      try {
        decodedKey = decodeURIComponent(entry.split('=')[0].replace(/\+/g, ' '));
      } catch (_) {
        abort();
      }
      return !Object.prototype.hasOwnProperty.call(additions, decodedKey);
    });
    Object.keys(additions).forEach(function (k) {
      kept.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(additions[k])));
    });
    return stem + (kept.length ? '?' + kept.join('&') : '');
  }

  function fetchEndpoint(targetUrl, expectJson) {
    resolveHttpTarget(targetUrl);
    var resp;
    try {
      resp = req(targetUrl, {
        headers: {
          'User-Agent': cfg.userAgent,
          Accept: 'application/json,text/html,*/*'
        }
      });
    } catch (_) {
      abort();
    }
    var payload = resp && resp.content;
    if (typeof payload !== 'string') abort();
    if (
      /(?:SafeLineChallenge|__cdn_pow|Checking your browser|系统安全验证|正在验证您的浏览器|人机验证|verify you are human)/i.test(payload) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(payload)
    ) {
      abort('drpy_verification_required');
    }
    if (resp.code < 200 || resp.code >= 300) abort();
    if (!expectJson) return payload;
    var parsed;
    try {
      parsed = JSON.parse(payload);
    } catch (_) {
      abort();
    }
    if (
      !isPlainMap(parsed) ||
      parsed.error ||
      (Object.prototype.hasOwnProperty.call(parsed, 'code') &&
        ![1, 200, '1', '200', true].includes(parsed.code))
    ) {
      abort();
    }
    return parsed;
  }

  function sanitizePoster(raw) {
    if (!raw) return '';
    try {
      var joined = joinUrl(cfg.api, String(raw));
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(joined) && !/[\x00-\x20\x7f\\]/.test(joined)
        ? joined
        : '';
    } catch (_) {
      return '';
    }
  }

  function mapVodRecord(entry, includeDetail) {
    if (!isPlainMap(entry) || entry.vod_id === undefined || entry.vod_id === null || !asText(entry.vod_name)) {
      abort();
    }
    var out = Object.assign(Object.create(null), entry, {
      vod_id: asText(entry.vod_id),
      vod_name: asText(entry.vod_name),
      vod_pic: sanitizePoster(entry.vod_pic)
    });
    if (includeDetail) {
      out.vod_content = pdfh('<div>' + asText(entry.vod_content || entry.vod_blurb) + '</div>', 'div&&Text');
      out.vod_play_from = asText(entry.vod_play_from);
      out.vod_play_url = asText(entry.vod_play_url);
    }
    return out;
  }

  function mapVodList(doc, includeDetail) {
    if (!Array.isArray(doc.list)) abort();
    return doc.list.map(function (row) {
      return mapVodRecord(row, includeDetail);
    });
  }

  function boundedInt(val, fallback) {
    if (typeof val !== 'number' && (typeof val !== 'string' || !/^\d+$/.test(val))) return fallback;
    var num = Number(val);
    return Number.isSafeInteger(num) && num >= 0 && num <= 1000000000 ? num : fallback;
  }

  function buildPageResult(doc, currentPage, items) {
    return {
      page: boundedInt(doc.page, currentPage),
      pagecount: boundedInt(doc.pagecount, currentPage),
      limit: boundedInt(doc.limit, items.length),
      total: boundedInt(doc.total, items.length),
      list: items
    };
  }

  function sanitizePlaybackHeaders(rawHeaders) {
    var hdr = rawHeaders;
    if (typeof hdr === 'string') {
      try {
        hdr = JSON.parse(hdr);
      } catch (_) {
        abort('drpy_media_unresolved');
      }
    }
    if (hdr === undefined || hdr === null) return { 'User-Agent': cfg.userAgent };
    if (!isPlainMap(hdr) || Object.keys(hdr).length > 64) abort('drpy_media_unresolved');
    var clean = {};
    Object.keys(hdr).forEach(function (k) {
      if (
        !/^[!#$%&'*+.^_`|~0-9a-z-]+$/i.test(k) ||
        typeof hdr[k] !== 'string' ||
        hdr[k].length > 8192 ||
        /[\r\n\0]/.test(hdr[k])
      ) {
        abort('drpy_media_unresolved');
      }
      if (!/^(host|connection|content-length|transfer-encoding)$/i.test(k)) {
        clean[k] = hdr[k];
      }
    });
    return clean;
  }

  __drpy.home = function () {
    var doc = fetchEndpoint(appendQueryParams(cfg.api, cfg.type === 4 ? { filter: 'true' } : {}), true);
    if (!Array.isArray(doc.class)) abort();
    var seenIds = Object.create(null);
    var categories = [];
    doc.class.forEach(function (entry) {
      if (!isPlainMap(entry) || entry.type_id === undefined || !asText(entry.type_name)) abort();
      var cid = asText(entry.type_id);
      var cname = asText(entry.type_name);
      if (seenIds[cid]) return;
      if (cfg.categories !== null && cfg.categories.indexOf(cname) < 0) return;
      if (cfg.excludedCategories !== null && cfg.excludedCategories.indexOf(cname) >= 0) return;
      seenIds[cid] = true;
      categories.push(Object.assign({}, entry, { type_id: cid, type_name: cname }));
    });
    var feedDoc = cfg.type === 1 ? fetchEndpoint(appendQueryParams(cfg.api, { ac: 'detail' }), true) : doc;
    homeSnapshot = { ts: Date.now(), list: mapVodList(feedDoc, false) };
    return { class: categories, filters: {}, list: homeSnapshot.list };
  };

  __drpy.homeVod = function () {
    if (!homeSnapshot || Date.now() - homeSnapshot.ts > 30000) {
      __drpy.home(false);
    }
    return { list: homeSnapshot.list };
  };

  __drpy.category = function (tid, pg, _filter, extend) {
    Object.keys(extend || {}).forEach(function (k) {
      var val = extend[k];
      if (val !== undefined && val !== null && asText(val).trim() !== '' && asText(val).trim() !== '全部') {
        abort('drpy_filter_not_supported');
      }
    });
    var doc = fetchEndpoint(appendQueryParams(cfg.api, { ac: 'detail', t: tid, pg: pg }), true);
    return buildPageResult(doc, pg, mapVodList(doc, false));
  };

  __drpy.detail = function (ids) {
    var doc = fetchEndpoint(appendQueryParams(cfg.api, { ac: 'detail', ids: ids }), true);
    return { list: mapVodList(doc, true) };
  };

  __drpy.search = function (keyword, _quick, pg) {
    var doc;
    if (cfg.searchBase) {
      var searchUrl = cfg.searchBase + 'index.php/vod/search/page/' + pg + '/wd/' + encodeURIComponent(keyword) + '.html';
      var html = fetchEndpoint(searchUrl, false);
      var matchedIds = [];
      var dedup = Object.create(null);
      pdfa(html, 'a[href*="index.php/vod/detail"]').forEach(function (anchor) {
        var href = pdfh(anchor, 'a&&href');
        var m = /(?:^|\/)id\/([^/?#]+)\.html(?:[?#]|$)/.exec(href);
        if (!m || pdfh(anchor, 'a&&Text').indexOf(keyword) < 0) return;
        var decodedId;
        try {
          decodedId = decodeURIComponent(m[1]);
        } catch (_) {
          abort();
        }
        if (!dedup[decodedId]) {
          dedup[decodedId] = true;
          matchedIds.push(decodedId);
        }
      });
      if (!matchedIds.length) {
        if (!/(?:暂无相关|没有找到|未找到|搜索结果|搜索到|无相关)/.test(pdfh(html, 'body&&Text'))) {
          abort();
        }
        return { page: pg, pagecount: pg, limit: 0, total: 0, list: [] };
      }
      if (matchedIds.length > 200) abort();
      doc = fetchEndpoint(appendQueryParams(cfg.api, { ac: 'detail', ids: matchedIds.join(',') }), true);
    } else {
      doc = fetchEndpoint(appendQueryParams(cfg.api, { ac: 'detail', wd: keyword, pg: pg }), true);
    }
    var filtered = mapVodList(doc, false).filter(function (row) {
      return row.vod_name.indexOf(keyword) >= 0;
    });
    return buildPageResult(doc, pg, filtered);
  };

  __drpy.play = function (flag, epId) {
    var doc;
    if (cfg.type === 4) {
      doc = fetchEndpoint(appendQueryParams(cfg.api, { play: epId, flag: flag }), true);
    } else if (cfg.playUrl) {
      doc = fetchEndpoint(cfg.playUrl + epId, true);
    } else {
      return {
        parse: 0,
        url: resolveHttpTarget(epId).url,
        header: { 'User-Agent': cfg.userAgent }
      };
    }
    if (typeof doc.url !== 'string' || !doc.url) abort('drpy_media_unresolved');
    var out = Object.assign({}, doc, {
      url: resolveHttpTarget(doc.url).url,
      header: sanitizePlaybackHeaders(doc.header === undefined ? doc.headers : doc.header)
    });
    out.parse = doc.parse === undefined ? 0 : Number(doc.parse);
    if (![0, 1].includes(out.parse)) abort('drpy_media_unresolved');
    delete out.headers;
    return out;
  };
}

module.exports = function t4Rule(config) {
  if (
    !config ||
    typeof config !== 'object' ||
    typeof config.userAgent !== 'string' ||
    !config.userAgent ||
    /[\r\n\0]/.test(config.userAgent) ||
    config.userAgent.length > 8192
  ) {
    throw Error('guard_artifact_invalid');
  }
  const normalized = normalizeConfig({
    siteUrl: config.api,
    type: config.type,
    ...(config.categories === null ? {} : { categories: config.categories }),
    ...(config.excludedCategories === null ? {} : { rmCategories: config.excludedCategories }),
    ...(config.searchBase ? { searchMode: 'web&' + config.searchBase } : {}),
    ...(config.playUrl ? { playUrl: config.playUrl } : {})
  });
  if (config.origin !== normalized.origin) {
    throw Error('guard_artifact_invalid');
  }
  normalized.userAgent = config.userAgent;
  return (
    'var cfg=' +
    JSON.stringify(normalized) +
    ';\nvar rule={title:"T4",host:cfg.origin,homeUrl:cfg.api,searchable:2,quickSearch:1,filterable:0,timeout:8000,预处理:"js:rule._install();",_install:' +
    registerT4Handlers.toString() +
    '};'
  );
};
