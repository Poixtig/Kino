// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

function encodeRuleValue(val) {
  if (typeof val === 'function') return val.toString();
  if (Array.isArray(val)) return '[' + val.map(encodeRuleValue).join(',') + ']';
  if (val && typeof val === 'object') {
    return '{' + Object.entries(val).map(([k, v]) => JSON.stringify(k) + ':' + encodeRuleValue(v)).join(',') + '}';
  }
  return JSON.stringify(val);
}

module.exports = function buildBttwooRule(config) {
  if (
    !config ||
    typeof config.origin !== 'string' ||
    !/^https?:\/\//.test(config.origin) ||
    typeof config.userAgent !== 'string' ||
    /[\r\n]/.test(config.userAgent) ||
    typeof config.playKey !== 'string' ||
    !config.playKey ||
    config.playKey.length > 256
  ) {
    throw new Error('endpoint configuration required');
  }

  const rule = {
    title: 'Bttwoo',
    host: config.origin,
    homeUrl: '/',
    url: '/filter?classify=fyclass&page=fypage',
    searchUrl: '/search?q=**',
    class_name: '电影&电视剧&动漫',
    class_url: '1&2&3',
    searchable: 2,
    quickSearch: 1,
    filterable: 0,
    limit: 24,
    timeout: 8000,
    headers: { 'User-Agent': config.userAgent },
    预处理: 'js:rule._init();',
    推荐: "js:VODS=rule._list(rule._home,'div[class*=\"4xl:grid-cols-8\"] div[data-vod-id]','home');",
    一级: 'js:VODS=rule._category(input,MY_FL);',
    搜索: "js:VODS=rule._list(rule._get(rule._catalog(input)),'div.group.relative','search');",
    二级: 'js:VOD=rule._detail(input);',
    play_parse: true,
    lazy: 'js:input=rule._play(input);',
    _address: function (rawUrl) {
      if (typeof rawUrl !== 'string' || !rawUrl || /[\x00-\x1f\x7f\\]/.test(rawUrl)) {
        unsupportedFeature('drpy_media_protocol');
      }
      var joined = joinUrl(cfg.origin, rawUrl);
      var parsed = /^(https?):\/\/([^/?#]+)([^?#]*)(?:[?#]|$)/i.exec(joined);
      if (!parsed || parsed[2].indexOf('@') !== -1) {
        unsupportedFeature('drpy_media_protocol');
      }
      return {
        url: joined,
        origin: parsed[1].toLowerCase() + '://' + parsed[2].toLowerCase(),
        path: parsed[3] || '/',
      };
    },
    _catalog: function (rawUrl) {
      var addr = this._address(rawUrl);
      if (addr.origin !== this._address(cfg.origin).origin) {
        unsupportedFeature('drpy_source_origin');
      }
      return addr.url;
    },
    _check: function (html) {
      if (/(?:verify you are human|checking your browser|人机验证)/i.test(pdfh(html, 'body&&Text'))) {
        unsupportedFeature('drpy_verification_required');
      }
      return html;
    },
    _get: function (url, referer) {
      var resp;
      try {
        resp = req(this._catalog(url), {
          timeout: 8000,
          headers: { 'User-Agent': cfg.userAgent, Referer: referer || cfg.origin },
        });
      } catch (err) {
        unsupportedFeature(/^drpy_[a-z_]+$/.test(err.message) ? err.message : 'drpy_source_unavailable');
      }
      var body = this._check(resp.content || '');
      if (resp.code < 200 || resp.code >= 300) {
        unsupportedFeature('drpy_source_unavailable');
      }
      return body;
    },
    _init: function () {
      this._home = this._get(cfg.origin);
      if (!pdfa(this._home, 'div[data-vod-id]').length) {
        unsupportedFeature('drpy_source_unavailable');
      }
    },
    _category: function (url, filters) {
      Object.keys(filters || {}).forEach(function (k) {
        var v = filters[k];
        if (v !== undefined && v !== null && String(v).trim() !== '' && String(v).trim() !== '全部') {
          unsupportedFeature('drpy_filter_not_supported');
        }
      });
      return this._list(this._get(url), 'div[data-vod-id]', 'cate');
    },
    _list: function (html, selector, mode) {
      this._check(html);
      var self = this;
      var dedup = {};
      return pdfa(html, selector).map(function (node) {
        if (pdfa(node, 'span:contains(VIP)').length) return null;
        var href = pdfh(node, 'a[href*="play"]&&href');
        var name = pdfh(node, 'img.object-cover&&alt');
        if (!href || !name) return null;
        var fullUrl = self._catalog(href);
        if (dedup[fullUrl]) return null;
        dedup[fullUrl] = true;
        var remarks = mode === 'home'
          ? pdfh(node, 'span.text-right&&Text')
          : mode === 'cate'
            ? pdfh(node, 'span.text-text-muted&&Text')
            : '';
        return {
          vod_id: fullUrl,
          vod_name: name,
          vod_pic: pd(node, 'img.object-cover&&data-src', cfg.origin),
          vod_remarks: remarks,
        };
      }).filter(Boolean);
    },
    _detail: function (url) {
      var html = this._get(url, this._catalog(url));
      var navData = pdfh(html, 'nav#navbar&&x-data');
      var linkMatch = /userlink:'([^']*)',/.exec(navData);
      var userlink = linkMatch ? linkMatch[1] : '';
      var self = this;
      var epList = pdfa(html, 'div[style] a[href*="play"]').map(function (anchor) {
        var href = pdfh(anchor, 'a&&href');
        var clickMatch = /handleEpisodeClick\(.*?,\s*'(\d+)'.*?\)/.exec(pdfh(anchor, 'a&&@click.prevent'));
        if (!href || !clickMatch) return '';
        var addr = self._address(self._catalog(href));
        if (!/^\/play\/[^/]+$/.test(addr.path)) return '';
        var payload = JSON.stringify({
          video: addr.path.slice(6),
          play_id: clickMatch[1],
          userlink: userlink,
        });
        return pdfh(anchor, 'span[x-show]&&Text') + '$' + base64Encode(payload);
      }).filter(Boolean);
      if (!epList.length) unsupportedFeature('drpy_source_unavailable');

      var detail = {
        vod_id: url,
        vod_name: pdfh(html, 'h1&&Text'),
        vod_pic: pd(html, 'img.object-cover&&src', cfg.origin),
        vod_content: pdfh(html, 'p[class="text-xs text-text-secondary leading-relaxed"]&&Text'),
        vod_play_from: '自动',
        vod_play_url: epList.join('#'),
      };
      pdfa(html, 'div[class="grid grid-cols-3 gap-2 text-xs"] div').forEach(function (cell) {
        var m = /^(导演|主演|编剧)\s*[:：]?\s*(.*)/.exec(pdfh(cell, 'div&&Text'));
        if (m) {
          detail[m[1] === '导演' ? 'vod_director' : m[1] === '主演' ? 'vod_actor' : 'vod_writer'] = m[2];
        }
      });
      return detail;
    },
    _play: function (raw) {
      var info;
      try {
        info = JSON.parse(raw);
      } catch (e) {
        unsupportedFeature('drpy_media_unresolved');
      }
      if (
        !info ||
        typeof info.video !== 'string' || !info.video || info.video.length > 256 ||
        typeof info.play_id !== 'string' || !/^\d+$/.test(info.play_id) ||
        typeof info.userlink !== 'string' || info.userlink.length > 2048
      ) {
        unsupportedFeature('drpy_media_unresolved');
      }
      var ts = String(Date.now());
      var sig = CryptoJS.HmacSHA256(info.play_id + ':' + ts + ':' + info.video, info.video).toString().slice(0, 32);
      var keyParam = '0';
      if (info.userlink && info.userlink !== '0') {
        var srcBytes = CryptoJS.enc.Utf8.parse(info.userlink);
        var maskBytes = CryptoJS.enc.Utf8.parse(cfg.playKey);
        var outWords = [];
        for (var i = 0; i < srcBytes.sigBytes; i++) {
          var sByte = (srcBytes.words[i >>> 2] >>> (24 - (i % 4) * 8)) & 0xff;
          var mIdx = i % maskBytes.sigBytes;
          var mByte = (maskBytes.words[mIdx >>> 2] >>> (24 - (mIdx % 4) * 8)) & 0xff;
          outWords[i >>> 2] = (outWords[i >>> 2] || 0) | ((sByte ^ mByte) << (24 - (i % 4) * 8));
        }
        keyParam = CryptoJS.enc.Base64.stringify(CryptoJS.lib.WordArray.create(outWords, srcBytes.sigBytes))
          .replace(/\+/g, '-')
          .replace(/\//g, '_');
      }
      var playPath = '/video/play?p=' + encodeURIComponent(info.play_id) +
        '&v=' + encodeURIComponent(info.video) +
        '&q=1080&s=' + sig + '&t=' + ts + '&k=' + encodeURIComponent(keyParam);
      var body = this._get(playPath);
      var doc;
      try {
        doc = JSON.parse(body);
      } catch (e) {
        unsupportedFeature('drpy_media_unresolved');
      }
      var qualities = doc && doc.data && doc.data.quality_urls;
      if (!Array.isArray(qualities) || !qualities.length) {
        unsupportedFeature('drpy_media_unresolved');
      }
      var chosen = this._address(qualities[qualities.length - 1].url);
      return { parse: 0, url: chosen.url };
    },
  };

  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule=' + encodeRuleValue(rule) + ';';
};
