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

module.exports = function buildDm84Rule(config) {
  if (
    !config ||
    typeof config.origin !== 'string' ||
    !/^https?:\/\//.test(config.origin) ||
    typeof config.parser !== 'string' ||
    !/^https?:\/\//.test(config.parser)
  ) {
    throw new Error('endpoint configuration required');
  }

  const rule = {
    title: 'Dm84',
    host: config.origin,
    homeUrl: '/',
    detailUrl: '/v/fyid',
    url: '/show-fyclass--fyfilter-fypage.html',
    filter_url: '{{fl.by|default("time",true)}}-{{fl.type|default("",true)}}--{{fl.year|default("",true)}}',
    searchUrl: '/s----------.html?wd=**',
    searchable: 2,
    quickSearch: 1,
    filterable: 1,
    headers: {
      'User-Agent': config.userAgent,
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
    },
    timeout: 8000,
    limit: 30,
    预处理: 'js:rule._init();',
    推荐: 'js:VODS=rule._list(rule._homeHtml||request(input));',
    一级: 'js:VODS=rule._list(request(input));',
    搜索: 'js:VODS=rule._list(request(input));',
    二级: 'js:VOD=rule._detail(input);',
    play_parse: true,
    lazy: 'js:input=rule._play(input);',
    _list: function (html) {
      return pdfa(html, 'div.item').map(function (node) {
        var href = pdfh(node, 'a.title&&href');
        return {
          vod_id: href.split('/').pop(),
          vod_name: pdfh(node, 'a.title&&Text'),
          vod_pic: pd(node, 'a.cover&&data-bg', cfg.origin),
          vod_remarks: pdfh(node, 'span.desc&&Text'),
        };
      }).filter(function (item) {
        return item.vod_id && item.vod_name;
      });
    },
    _init: function () {
      var html;
      try {
        html = request(cfg.origin);
      } catch (e) {
        unsupportedFeature('drpy_source_unavailable');
      }
      this._homeHtml = html;
      var cats = pdfa(html, 'ul.nav_row > li > a').map(function (link) {
        var match = /\/list-(\d+)\.html/.exec(pdfh(link, 'a&&href'));
        return match ? { id: match[1], name: pdfh(link, 'a&&Text') } : null;
      }).filter(Boolean);
      if (!cats.length) unsupportedFeature('drpy_source_unavailable');
      this.class_name = cats.map(function (c) { return c.name; }).join('&');
      this.class_url = cats.map(function (c) { return c.id; }).join('&');
      this.filter = {};
      var self = this;
      cats.forEach(function (c) {
        try {
          var groups = pdfa(
            request(joinUrl(cfg.origin, '/list-' + c.id + '.html'), { timeout: 2000 }),
            'ul.list_filter > li > div',
          );
          if (groups.length < 3) throw new Error('missing filter groups');
          self.filter[c.id] = ['type', 'year', 'by'].map(function (key, idx) {
            return {
              key: key,
              name: ['类型', '时间', '排序'][idx],
              value: pdfa(groups[idx], 'a').map(function (el) {
                var label = pdfh(el, 'a&&Text');
                var val = label;
                if (key === 'by') {
                  val = label.replace('按时间', 'time').replace('按人气', 'hits').replace('按评分', 'score');
                }
                if (label === '全部') val = '';
                return { n: label.replace('按', ''), v: val };
              }).filter(function (opt) { return opt.n; }),
            };
          });
        } catch (e) {
          self.filter[c.id] = [];
        }
      });
    },
    _detail: function (url) {
      var html = request(url);
      var tabs = pdfa(html, 'ul.tab_control > li');
      var lists = pdfa(html, 'ul.play_list');
      var origins = [];
      var episodeGroups = [];
      tabs.forEach(function (tab, idx) {
        if (!lists[idx]) return;
        var eps = pdfa(lists[idx], 'a').map(function (a) {
          return pdfh(a, 'a&&Text') + '$' + pd(a, 'a&&href', cfg.origin);
        });
        if (eps.length) {
          origins.push(pdfh(tab, 'li&&Text'));
          episodeGroups.push(eps.join('#'));
        }
      });
      return {
        vod_id: url,
        vod_name: pdfh(html, 'h1.v_title&&Text'),
        vod_pic: pdfh(html, 'meta[property="og:image"]&&content'),
        vod_area: pdfh(html, 'meta[name="og:video:area"]&&content'),
        vod_year: pdfh(html, 'meta[name="og:video:release_date"]&&content'),
        type_name: pdfh(html, 'meta[name="og:video:class"]&&content'),
        vod_actor: pdfh(html, 'meta[name="og:video:actor"]&&content'),
        vod_director: pdfh(html, 'meta[name="og:video:director"]&&content'),
        vod_content: pdfh(html, 'meta[property="og:description"]&&content'),
        vod_remarks: pdfh(html, 'p.v_desc > span.desc&&Text'),
        vod_play_from: origins.join('$$$'),
        vod_play_url: episodeGroups.join('$$$'),
      };
    },
    _address: function (rawUrl) {
      if (typeof rawUrl !== 'string' || !rawUrl || /[\x00-\x20\x7f\\]/.test(rawUrl)) {
        unsupportedFeature('drpy_media_protocol');
      }
      var joined;
      try {
        joined = joinUrl(cfg.origin, rawUrl);
      } catch (e) {
        unsupportedFeature('drpy_media_protocol');
      }
      var m = /^(https?):\/\/([^/?#]+)([^?#]*)(?:[?#]|$)/i.exec(joined);
      if (!m || m[2].indexOf('@') !== -1) {
        unsupportedFeature('drpy_media_protocol');
      }
      return {
        url: joined,
        origin: m[1].toLowerCase() + '://' + m[2].toLowerCase(),
        pathname: m[3] || '/',
      };
    },
    _play: function (rawUrl) {
      var page = this._address(rawUrl);
      var html = request(page.url);
      var iframeSrc = pdfh(html, 'iframe&&src');
      var resolved = '';
      var parser = this._address(cfg.parser);
      if (iframeSrc) {
        var frame = this._address(iframeSrc);
        if (frame.origin === parser.origin) {
          html = request(frame.url);
        } else if (/\.(?:m3u8|mp4)$/i.test(frame.pathname)) {
          resolved = frame.url;
        }
      }
      if (!resolved) {
        var scripts = pdfa(html, 'script');
        for (var i = 0; i < scripts.length; i++) {
          var body = pdfh(scripts[i], 'script&&Html').trim();
          if (body.indexOf('window.__HHJX_BOOTSTRAP__') !== 0 && body.indexOf('var player_') !== 0) {
            continue;
          }
          var open = body.indexOf('{');
          var close = body.lastIndexOf('}');
          if (open < 0 || close <= open) continue;
          var bootstrap = JSON.parse(body.substring(open, close + 1));
          var resp = req(parser.url, {
            method: 'POST',
            headers: {
              'User-Agent': cfg.userAgent,
              Origin: parser.origin,
              'Content-Type': 'application/json',
            },
            body: JSON.stringify({
              url: bootstrap.url,
              t: Number(bootstrap.t) || 0,
              key: bootstrap.key,
              client_fallback: false,
            }),
            timeout: 8000,
          });
          if (resp.code !== 200) throw new Error('Dm84 parser HTTP ' + resp.code);
          resolved = JSON.parse(resp.content).url || '';
          if (resolved) break;
        }
      }
      if (!resolved) unsupportedFeature('drpy_media_unresolved');
      return { parse: 0, url: this._address(resolved).url, header: { 'User-Agent': cfg.userAgent } };
    },
  };

  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule=' + encodeRuleValue(rule) + ';';
};
