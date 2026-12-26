// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const { normalizeConfig } = require('./drpy-apptt-extractor.cjs');

/**
 * Installs AppTT v3 API handlers onto __drpy inside the isolated worker VM.
 */
function registerAppTTHandlers() {
  var lineParserUrls = Object.create(null);
  var permittedRoutes = [
    '/v3/type/top_type',
    '/v3/type/tj_vod',
    '/v3/home/type_search',
    '/v3/home/vod_details',
    '/v3/home/search'
  ];

  function abort(code) {
    unsupportedFeature(code || 'drpy_source_unavailable');
  }

  function isRecord(val) {
    return Boolean(val) && typeof val === 'object' && !Array.isArray(val);
  }

  function asText(val) {
    return val === undefined || val === null ? '' : String(val);
  }

  function resolveUrl(raw, baseUrl) {
    if (typeof raw !== 'string' || !raw || raw.length > 8192 || /[\x00-\x20\x7f\\]/.test(raw)) {
      abort('drpy_media_protocol');
    }
    var joined;
    try {
      joined = joinUrl(baseUrl || cfg.origin + '/', raw);
    } catch (_) {
      abort('drpy_media_protocol');
    }
    var parts = /^(https?):\/\/([^/?#@]+)([^#]*)$/i.exec(joined);
    if (!parts) abort('drpy_media_protocol');
    return {
      url: joined,
      origin: parts[1].toLowerCase() + '://' + parts[2].toLowerCase()
    };
  }

  function sanitizePoster(primary, secondary) {
    var pick = asText(primary).trim() || asText(secondary).trim();
    if (!pick) return '';
    try {
      var resolved = joinUrl(cfg.origin + '/', pick);
      return /^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(resolved) && !/[\x00-\x20\x7f\\]/.test(resolved)
        ? resolved
        : '';
    } catch (_) {
      return '';
    }
  }

  function rejectIfChallenge(body) {
    if (
      /(?:SafeLineChallenge|__cdn_pow|Checking your browser|系统安全验证|正在验证您的浏览器|人机验证|verify you are human)/i.test(body) ||
      /<input[^>]+(?:name|id)=["']?(?:verify|validate|captcha)/i.test(body)
    ) {
      abort('drpy_verification_required');
    }
  }

  function postMultipart(route, extraFields) {
    if (permittedRoutes.indexOf(route) < 0) abort('drpy_source_response');
    var unixSec = String(Math.floor(Date.now() / 1000));
    var signature = CryptoJS.MD5(cfg.signKey + unixSec).toString();
    var formFields = Object.assign({ sign: signature, timestamp: unixSec }, extraFields || {});
    var boundary = '----KinoAppTTBoundary7MA4YWxkTrZu0gW';
    var chunks = [];
    Object.keys(formFields).forEach(function (fieldName) {
      chunks.push(
        '--' + boundary + '\r\n' +
        'Content-Disposition: form-data; name="' + fieldName + '"\r\n\r\n' +
        asText(formFields[fieldName]) + '\r\n'
      );
    });
    chunks.push('--' + boundary + '--\r\n');

    var resp;
    try {
      resp = req(cfg.api + route, {
        method: 'POST',
        body: chunks.join(''),
        headers: {
          'User-Agent': cfg.userAgent,
          'Content-Type': 'multipart/form-data; boundary=' + boundary,
          Accept: 'application/json,*/*'
        },
        redirect: 0,
        timeout: 10000
      });
    } catch (err) {
      abort(/^drpy_[a-z_]+$/.test(err && err.message) ? err.message : 'drpy_source_unavailable');
    }

    var body = resp && resp.content;
    if (typeof body !== 'string') abort();
    rejectIfChallenge(body);
    if (resp.code < 200 || resp.code >= 300) abort();

    var envelope;
    try {
      envelope = JSON.parse(body);
    } catch (_) {
      abort('drpy_source_response');
    }
    if (
      !isRecord(envelope) ||
      (Object.prototype.hasOwnProperty.call(envelope, 'code') &&
        ![1, 200, '1', '200', true].includes(envelope.code))
    ) {
      abort();
    }
    if (!isRecord(envelope.data)) abort('drpy_source_response');
    return envelope.data;
  }

  function mapCard(row) {
    if (!isRecord(row) || row.vod_id === undefined || row.vod_id === null || !asText(row.vod_name).trim()) {
      return null;
    }
    return {
      vod_id: asText(row.vod_id).trim(),
      vod_name: asText(row.vod_name).trim(),
      vod_pic: sanitizePoster(row.vod_pic, row.vod_pic_thumb),
      vod_remarks: asText(row.vod_remarks).trim()
    };
  }

  __drpy.home = function () {
    var payload = postMultipart('/v3/type/top_type', {});
    if (!Array.isArray(payload.list)) abort('drpy_source_response');
    var categories = [];
    payload.list.forEach(function (entry) {
      if (!isRecord(entry) || entry.type_id === undefined || !asText(entry.type_name).trim()) return;
      categories.push({
        type_id: asText(entry.type_id).trim(),
        type_name: asText(entry.type_name).trim()
      });
    });
    return { class: categories, filters: {} };
  };

  __drpy.homeVod = function () {
    var payload = postMultipart('/v3/type/tj_vod', {});
    if (!Array.isArray(payload.type_vod)) abort('drpy_source_response');
    var items = [];
    var seen = Object.create(null);
    payload.type_vod.forEach(function (section) {
      if (!isRecord(section) || !Array.isArray(section.vod)) return;
      section.vod.forEach(function (row) {
        var mapped = mapCard(row);
        if (mapped && !seen[mapped.vod_id]) {
          seen[mapped.vod_id] = true;
          items.push(mapped);
        }
      });
    });
    return { list: items };
  };

  __drpy.category = function (tid, pg, _filter, extend) {
    Object.keys(extend || {}).forEach(function (k) {
      var val = extend[k];
      if (val !== undefined && val !== null && asText(val).trim() !== '' && asText(val).trim() !== '全部') {
        abort('drpy_filter_not_supported');
      }
    });
    var pageNo = Math.max(1, Number(pg) || 1);
    var payload = postMultipart('/v3/home/type_search', {
      type_id: asText(tid),
      limit: '12',
      page: String(pageNo)
    });
    if (!Array.isArray(payload.list)) abort('drpy_source_response');
    var items = [];
    payload.list.forEach(function (row) {
      var mapped = mapCard(row);
      if (mapped) items.push(mapped);
    });
    var pageCount = Number.isInteger(payload.pagecount) && payload.pagecount > 0
      ? payload.pagecount
      : (items.length < 12 ? pageNo : pageNo + 1);
    var totalCount = Number.isInteger(payload.total) && payload.total >= 0 ? payload.total : pageCount * 12;
    return { page: pageNo, pagecount: pageCount, limit: 12, total: totalCount, list: items };
  };

  __drpy.search = function (keyword, _quick, pg) {
    var pageNo = Math.max(1, Number(pg) || 1);
    if (pageNo >= 2) return { page: pageNo, pagecount: 1, limit: 0, total: 0, list: [] };
    var term = asText(keyword).trim();
    if (!term) return { page: 1, pagecount: 1, limit: 0, total: 0, list: [] };
    var payload = postMultipart('/v3/home/search', { keyword: term });
    if (!Array.isArray(payload.list)) abort('drpy_source_response');
    var hits = [];
    payload.list.forEach(function (row) {
      var mapped = mapCard(row);
      if (mapped && mapped.vod_name.indexOf(term) >= 0) hits.push(mapped);
    });
    return { page: 1, pagecount: 1, limit: hits.length, total: hits.length, list: hits };
  };

  __drpy.detail = function (rawId) {
    var vodId = asText(rawId).split(',')[0].trim();
    if (!/^\d{1,20}$/.test(vodId)) abort('drpy_invalid_id');
    var payload = postMultipart('/v3/home/vod_details', { vod_id: vodId });
    var synopsis = asText(payload.vod_content || payload.vod_blurb)
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"')
      .replace(/<[^>]+>/g, '')
      .replace(/\\n/g, ' ')
      .trim();

    var sources = Array.isArray(payload.vod_play_list) ? payload.vod_play_list : [];
    var lineNames = [];
    var lineEpisodes = [];
    lineParserUrls = Object.create(null);

    sources.forEach(function (line, lineIdx) {
      if (!isRecord(line) || !Array.isArray(line.urls)) return;
      var flag = asText(line.flag || line.name || line.title || ('线路' + (lineIdx + 1))).trim();
      if (!flag) return;
      var entries = [];
      line.urls.forEach(function (ep, epIdx) {
        if (!isRecord(ep) || !asText(ep.url).trim()) return;
        var label = asText(ep.name || ('第' + (epIdx + 1) + '集')).replace(/[$#]/g, ' ').trim();
        entries.push((label || ('第' + (epIdx + 1) + '集')) + '$' + asText(ep.url).trim());
      });
      if (!entries.length) return;
      if (Array.isArray(line.parse_urls)) {
        for (var i = 0; i < line.parse_urls.length; i++) {
          var cand = asText(line.parse_urls[i]).trim();
          if (cand && cand !== 'null' && /^https?:\/\//i.test(cand) && !/[\x00-\x20\x7f\\]/.test(cand)) {
            try {
              lineParserUrls[flag] = resolveUrl(cand).url;
              break;
            } catch (_) {
              globalThis.__drpyUnsupported = null;
            }
          }
        }
      }
      lineNames.push(flag);
      lineEpisodes.push(entries.join('#'));
    });

    return {
      list: [{
        vod_id: asText(payload.vod_id || vodId).trim(),
        vod_name: asText(payload.vod_name).trim() || vodId,
        vod_pic: sanitizePoster(payload.vod_pic, payload.vod_pic_thumb),
        vod_year: asText(payload.vod_year).trim(),
        vod_area: asText(payload.vod_area).trim(),
        vod_remarks: asText(payload.vod_remarks).trim(),
        vod_actor: asText(payload.vod_actor).trim(),
        vod_director: asText(payload.vod_director).trim(),
        vod_content: synopsis,
        vod_play_from: lineNames.join('$$$'),
        vod_play_url: lineEpisodes.join('$$$')
      }]
    };
  };

  __drpy.play = function (flag, rawId) {
    var targetId = asText(rawId).trim();
    if (!targetId) abort('drpy_media_unresolved');
    var parserBase = lineParserUrls[asText(flag)];
    if (parserBase && !/\.(?:m3u8|mp4)(?:[?#]|$)/i.test(targetId)) {
      var resolveEndpoint = resolveUrl(parserBase + targetId).url;
      var resp;
      try {
        resp = req(resolveEndpoint, {
          headers: { 'User-Agent': cfg.userAgent, Accept: 'application/json,*/*' },
          redirect: 0,
          timeout: 10000
        });
      } catch (_) {
        abort('drpy_media_unresolved');
      }
      if (!resp || resp.code < 200 || resp.code >= 300 || typeof resp.content !== 'string') {
        abort('drpy_media_unresolved');
      }
      rejectIfChallenge(resp.content);
      var parsed;
      try {
        parsed = JSON.parse(resp.content);
      } catch (_) {
        abort('drpy_media_unresolved');
      }
      var mediaUrl = asText((isRecord(parsed.data) ? parsed.data.url : '') || parsed.url).trim();
      if (!mediaUrl || mediaUrl === 'null') abort('drpy_media_unresolved');
      return { parse: 0, url: resolveUrl(mediaUrl).url, header: { 'User-Agent': cfg.userAgent } };
    }
    return { parse: 0, url: resolveUrl(targetId).url, header: { 'User-Agent': cfg.userAgent } };
  };
}

module.exports = function appttRule(config) {
  const cfg = normalizeConfig(config);
  return (
    'var cfg=' +
    JSON.stringify(cfg) +
    ';\nvar rule={title:"AppTT",host:cfg.origin,homeUrl:"/",searchable:2,quickSearch:1,filterable:0,timeout:10000,预处理:"js:rule._install();",_install:' +
    registerAppTTHandlers.toString() +
    '};'
  );
};
