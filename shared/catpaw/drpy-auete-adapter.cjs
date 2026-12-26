// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

function encodeJsLiteral(val) {
  if (typeof val === 'function') return val.toString();
  if (Array.isArray(val)) return '[' + val.map(encodeJsLiteral).join(',') + ']';
  if (val && typeof val === 'object') {
    return '{' + Object.entries(val).map(([k, v]) => JSON.stringify(k) + ':' + encodeJsLiteral(v)).join(',') + '}';
  }
  return JSON.stringify(val);
}

const SUBTYPE_MAP = {
  Movie: [
    ['喜剧片', 'xjp'], ['动作片', 'dzp'], ['爱情片', 'aqp'], ['科幻片', 'khp'],
    ['恐怖片', 'kbp'], ['惊悚片', 'jsp'], ['战争片', 'zzp'], ['剧情片', 'jqp']
  ],
  Tv: [
    ['美剧', 'oumei'], ['韩剧', 'hanju'], ['日剧', 'riju'], ['泰剧', 'yataiju'],
    ['网剧', 'wangju'], ['台剧', 'taiju'], ['国产', 'neidi'], ['港剧', 'tvbgj']
  ],
  Zy: [['国综', 'guozong'], ['韩综', 'hanzong'], ['美综', 'meizong']],
  Dm: [['动画', 'donghua'], ['日漫', 'riman'], ['国漫', 'guoman'], ['美漫', 'meiman']],
  qita: [
    ['纪录片', 'Jlp'], ['经典片', 'Jdp'], ['经典剧', 'Jdj'],
    ['网大电影', 'wlp'], ['国产老电影', 'laodianying']
  ]
};

module.exports = function aueteRule(config) {
  if (!config || !/^https?:\/\//.test(config.origin) || !/^https?:\/\//.test(config.mediaBase)) {
    throw Error('endpoint configuration required');
  }

  const filterSpec = Object.fromEntries(
    Object.entries(SUBTYPE_MAP).map(([cat, pairs]) => [
      cat,
      [{ key: 'type', name: '分类', value: [{ n: '全部', v: '' }, ...pairs.map(([n, v]) => ({ n, v }))] }]
    ])
  );

  const spiderRule = {
    title: 'Auete',
    host: config.origin,
    homeUrl: '/',
    url: '/fyclass/fyfilterindexfypage.html[/fyclass/fyfilterindex.html]',
    filter_url: '{% if fl.type %}{{fl.type}}/{% endif %}',
    searchUrl: '/auete4so.php?page=fypage',
    searchable: 2,
    quickSearch: 1,
    filterable: 1,
    limit: 20,
    timeout: 8000,
    headers: {
      'User-Agent': config.userAgent,
      'Accept-Language': 'zh-CN,zh;q=0.8,en;q=0.2'
    },
    filter: filterSpec,
    预处理: 'js:rule._init();',
    推荐: 'js:VODS=rule._list(pdfa(rule._homeHtml,"ul.threadlist")[0]||"");',
    一级: 'js:VODS=rule._list(rule._get(rule._categoryUrl(input,MY_FL)));',
    搜索: 'js:VODS=rule._list(rule._get("/auete4so.php?searchword="+encodeURIComponent(KEY)+"&page="+MY_PAGE));',
    二级: 'js:VOD=rule._detail(input);',
    play_parse: true,
    lazy: 'js:input=rule._play(input);',

    _address: function (raw, baseUrl) {
      if (typeof raw !== 'string' || !raw || /[\x00-\x1f\x7f\\]/.test(raw)) {
        unsupportedFeature('drpy_media_protocol');
      }
      var resolved;
      try {
        resolved = joinUrl(baseUrl || cfg.origin, raw);
      } catch (_) {
        unsupportedFeature('drpy_media_protocol');
      }
      var m = /^(https?):\/\/([^/?#]+)([^?#]*)(?:[?#]|$)/i.exec(resolved);
      if (!m || m[2].indexOf('@') !== -1) unsupportedFeature('drpy_media_protocol');
      return {
        url: resolved,
        origin: m[1].toLowerCase() + '://' + m[2].toLowerCase(),
        pathname: m[3] || '/'
      };
    },

    _activeOrigin: function () {
      return this._resolvedOrigin || this._address(cfg.origin).origin;
    },

    _sameSiteUpgrade: function (srcOrigin, dstOrigin) {
      if (srcOrigin === dstOrigin) return true;
      var sm = /^(https?):\/\/([^/:]+)(:\d+)?$/i.exec(srcOrigin);
      var dm = /^(https?):\/\/([^/:]+)(:\d+)?$/i.exec(dstOrigin);
      if (!sm || !dm || (sm[3] || '') !== (dm[3] || '')) return false;
      if (sm[1].toLowerCase() === 'https' && dm[1].toLowerCase() !== 'https') return false;
      var sHost = sm[2].toLowerCase().replace(/^www\./, '');
      var dHost = dm[2].toLowerCase().replace(/^www\./, '');
      return sHost === dHost && sHost.indexOf('.') > 0;
    },

    _catalogUrl: function (raw) {
      var curOrigin = this._activeOrigin();
      var info = this._address(raw, curOrigin);
      if (!this._sameSiteUpgrade(this._address(cfg.origin).origin, info.origin)) {
        unsupportedFeature('drpy_source_origin');
      }
      return info.origin === curOrigin ? info.url : (curOrigin + info.url.slice(info.origin.length));
    },

    _header: function (hdrs, targetName) {
      var found = Object.keys(hdrs || {}).find(function (k) { return k.toLowerCase() === targetName; });
      return found ? String(hdrs[found]) : '';
    },

    _validCookie: function (ck) {
      return Boolean(
        ck &&
        (ck.owner === this._address(cfg.origin).origin || ck.owner === this._activeOrigin()) &&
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
    },

    _receiveCookies: function (target, hdrs) {
      var self = this;
      var snapshot = JSON.stringify(this._cookies);
      this._cookies = this._cookies.filter(function (c) { return self._validCookie(c); });
      var setCookie = this._header(hdrs, 'set-cookie');
      setCookie.split(/\r?\n|,(?=\s*[^;,=\s]+\s*=)/).forEach(function (line) {
        var segs = line.split(';');
        var head = segs.shift();
        var eq = head.indexOf('=');
        if (eq < 1) return;
        var ck = {
          owner: target.origin,
          name: head.slice(0, eq).trim(),
          value: head.slice(eq + 1).trim(),
          path: target.pathname.slice(0, target.pathname.lastIndexOf('/')) || '/',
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
        var host = target.origin.replace(/^https?:\/\//, '').replace(/:\d+$/, '');
        if (domain && domain !== host && !host.endsWith('.' + domain)) return;
        if (ck.secure && !target.origin.startsWith('https:')) return;
        if (maxAge !== null) ck.expires = maxAge <= 0 ? 0 : Date.now() + Math.min(maxAge, 31536000) * 1000;
        if (!/^[!#$%&'*+.^_`|~0-9a-z-]+$/i.test(ck.name) || /[\x00-\x20\x7f;,]/.test(ck.value) || ck.value.length > 8192) return;
        self._cookies = self._cookies.filter(function (prev) {
          return prev.owner !== ck.owner || prev.path !== ck.path || prev.name !== ck.name;
        });
        if (self._validCookie(ck)) self._cookies.push(ck);
      });
      this._cookies = this._cookies.slice(-64);
      if (JSON.stringify(this._cookies).length > 96 * 1024) unsupportedFeature('drpy_storage_limit');
      if (JSON.stringify(this._cookies) !== snapshot) local.set('auete-v1', 'cookies', this._cookies);
    },

    _send: function (rawUrl, options) {
      var self = this;
      var target = this._address(this._catalogUrl(rawUrl));
      var opts = options || {};
      var headers = Object.assign({}, this.headers, opts.headers || {});
      var matching = this._cookies
        .filter(function (c) {
          return self._validCookie(c) &&
            (!c.secure || target.origin.startsWith('https:')) &&
            (target.pathname === c.path || target.pathname.startsWith(c.path.endsWith('/') ? c.path : c.path + '/'));
        })
        .sort(function (a, b) { return b.path.length - a.path.length; });
      if (matching.length) {
        headers.Cookie = matching.map(function (c) { return c.name + '=' + c.value; }).join('; ');
      }
      var reqOpts = Object.assign({}, opts, { headers: headers, timeout: 8000, redirect: 0 });
      delete reqOpts.redirected;

      var resp;
      try {
        resp = req(target.url, reqOpts);
      } catch (_) {
        unsupportedFeature('drpy_source_unavailable');
      }
      if (!resp || typeof resp.content !== 'string') unsupportedFeature('drpy_source_unavailable');
      this._receiveCookies(target, resp.headers);

      if ([301, 302, 303, 307, 308].includes(resp.code)) {
        var next = this._address(this._header(resp.headers, 'location'), target.url);
        if (opts.method === 'POST') {
          if (
            next.origin !== target.origin ||
            opts.redirected ||
            ![302, 303].includes(resp.code) ||
            next.pathname !== '/auete4so.php'
          ) {
            unsupportedFeature('drpy_source_unavailable');
          }
          return resp;
        }
        if (opts.redirected || !this._sameSiteUpgrade(target.origin, next.origin)) {
          unsupportedFeature('drpy_source_unavailable');
        }
        if (next.origin !== target.origin) this._resolvedOrigin = next.origin;
        return this._send(next.url, Object.assign({}, opts, { redirected: true }));
      }
      if (resp.code < 200 || resp.code >= 300) unsupportedFeature('drpy_source_unavailable');
      return resp;
    },

    _verificationForm: function (html, referer) {
      var $ = DRPYDeps.cheerio.load(html, { xml: { xmlMode: false, decodeEntities: true } }, false);
      var inputs = $('input[name="validate"]');
      var imgs = $('img[src*="vdimgck"]');
      if (!inputs.length || !imgs.length) return null;
      var form = inputs.first().closest('form');
      var hiddenWord = form.find('input[type="hidden"][name="searchword"]');
      var refInfo = this._address(this._catalogUrl(referer));
      var actionInfo = this._address(form.attr('action') || '', refInfo.url);
      var imgInfo = this._address(form.find('img[src*="vdimgck"]').first().attr('src') || '', refInfo.url);
      if (
        inputs.length !== 1 ||
        hiddenWord.length !== 1 ||
        String(form.attr('method')).toLowerCase() !== 'post' ||
        refInfo.pathname !== '/auete4so.php' ||
        actionInfo.origin !== refInfo.origin ||
        actionInfo.pathname !== refInfo.pathname ||
        !/[?&]scheckAC=check(?:&|$)/.test(actionInfo.url) ||
        imgInfo.origin !== refInfo.origin ||
        imgInfo.pathname !== '/include/vdimgck.php' ||
        typeof hiddenWord.val() !== 'string' ||
        hiddenWord.val().length > 2048
      ) {
        unsupportedFeature('drpy_verification_unavailable');
      }
      return { referer: refInfo.url, action: actionInfo.url, image: imgInfo.url, word: hiddenWord.val() };
    },

    _get: function (rawUrl) {
      var fullUrl = this._catalogUrl(rawUrl);
      var html = this._send(fullUrl).content;
      var form = this._verificationForm(html, fullUrl);
      if (form) {
        this._challenge = null;
        this._verification = form;
        local.set('auete-v1', 'verification', form);
        unsupportedFeature('drpy_verification_required');
      }
      return html;
    },

    _verificationAction: function (raw) {
      var reqData;
      try {
        reqData = JSON.parse(raw);
      } catch (_) {
        unsupportedFeature('drpy_action_invalid');
      }
      if (!reqData || reqData.type !== 'verification') unsupportedFeature('drpy_action_invalid');
      var pending = this._verification;
      if (!pending || typeof pending.referer !== 'string') unsupportedFeature('drpy_verification_unavailable');

      if (reqData.operation === 'challenge') {
        this._challenge = null;
        var html = this._send(this._catalogUrl(pending.referer)).content;
        pending = this._verificationForm(html, pending.referer);
        if (!pending) unsupportedFeature('drpy_verification_unavailable');
        this._verification = pending;
        local.set('auete-v1', 'verification', pending);
        var sep = pending.image.indexOf('?') < 0 ? '?' : '&';
        var imgResp = this._send(pending.image + sep + 'get=' + Date.now(), {
          buffer: 2,
          headers: { Referer: pending.referer }
        });
        var mime = this._header(imgResp.headers, 'content-type').split(';')[0].trim().toLowerCase();
        if (
          !['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(mime) ||
          imgResp.content.length > 350000 ||
          !/^[A-Za-z0-9+/]+={0,2}$/.test(imgResp.content)
        ) {
          unsupportedFeature('drpy_verification_unavailable');
        }
        this._challenge = {
          id: Date.now().toString(36) + Math.random().toString(36).slice(2),
          until: Date.now() + 180000
        };
        return { type: 'image', id: this._challenge.id, mime: mime, imageBase64: imgResp.content };
      }

      if (reqData.operation === 'submit') {
        if (
          !this._challenge ||
          this._challenge.id !== reqData.id ||
          this._challenge.until < Date.now() ||
          typeof reqData.code !== 'string' ||
          !/^[A-Za-z0-9]{4,6}$/.test(reqData.code)
        ) {
          unsupportedFeature('drpy_action_invalid');
        }
        var postResp = this._send(pending.action, {
          method: 'POST',
          data: 'validate=' + encodeURIComponent(reqData.code) + '&searchword=' + encodeURIComponent(pending.word),
          headers: {
            'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
            Referer: pending.referer,
            Origin: this._address(cfg.origin).origin
          }
        });
        if (this._verificationForm(postResp.content, pending.referer)) return { verified: false };
        var retryHtml = this._send(pending.referer).content;
        if (this._verificationForm(retryHtml, pending.referer)) return { verified: false };
        if (!this._list(retryHtml).length && !pdfa(retryHtml, 'ul.threadlist').length) {
          unsupportedFeature('drpy_verification_unavailable');
        }
        this._challenge = null;
        this._verification = null;
        local.delete('auete-v1', 'verification');
        return { verified: true };
      }

      unsupportedFeature('drpy_action_invalid');
    },

    _categoryUrl: function (rawUrl, extend) {
      var addr = this._address(this._catalogUrl(rawUrl));
      var parts = /^\/(Movie|Tv|Zy|Dm|qita)\/(?:([^/]+)\/)?(index(?:[1-9]\d*)?\.html)$/.exec(addr.pathname);
      if (!parts) unsupportedFeature('drpy_filter_not_supported');
      var ext = extend || {};
      function isActive(v) {
        return v !== undefined && v !== null && String(v).trim() !== '' && String(v).trim() !== '全部';
      }
      Object.keys(ext).forEach(function (k) {
        if (k !== 'type' && k !== 'class' && isActive(ext[k])) {
          unsupportedFeature('drpy_filter_not_supported');
        }
      });
      var pathSeg = '';
      try {
        pathSeg = parts[2] ? decodeURIComponent(parts[2]) : '';
      } catch (_) {
        unsupportedFeature('drpy_filter_not_supported');
      }
      var typeGroups = (this.filter[parts[1]] || []).filter(function (g) { return g.key === 'type'; });
      var allowed = typeGroups.length ? typeGroups[0].value : [];
      var chosen = '';
      [pathSeg, ext.type, ext['class']].filter(isActive).forEach(function (val) {
        var trimmed = String(val).trim();
        var hits = allowed.filter(function (opt) {
          return opt.v && (trimmed === opt.v || trimmed === opt.n || trimmed === opt.n.replace(/片$/, ''));
        });
        if (hits.length !== 1 || (chosen && chosen !== hits[0].v)) {
          unsupportedFeature('drpy_filter_not_supported');
        }
        chosen = hits[0].v;
      });
      return this._catalogUrl('/' + parts[1] + '/' + (chosen ? chosen + '/' : '') + parts[3]);
    },

    _init: function () {
      var self = this;
      this._cookies = local.get('auete-v1', 'cookies') || [];
      if (!Array.isArray(this._cookies)) this._cookies = [];
      this._verification = local.get('auete-v1', 'verification');
      this._challenge = null;
      __drpy.action = function (raw) { return self._verificationAction(raw); };

      var html = this._get(cfg.origin);
      this._homeHtml = html;
      var seen = Object.create(null);
      var navItems = pdfa(html, 'ul.navbar-nav > li a')
        .map(function (anchor) {
          var m = /\/(Movie|Tv|Zy|Dm|qita)\/index\.html(?:[?#]|$)/.exec(pdfh(anchor, 'a&&href'));
          if (!m || seen[m[1]]) return null;
          seen[m[1]] = true;
          return { id: m[1], name: pdfh(anchor, 'a&&Text') };
        })
        .filter(Boolean);
      if (!navItems.length) unsupportedFeature('drpy_source_unavailable');
      this.class_url = navItems.map(function (c) { return c.id; }).join('&');
      this.class_name = navItems.map(function (c) { return c.name; }).join('&');
    },

    _list: function (html) {
      if (pdfa(html, 'input[name="validate"]').length && pdfa(html, 'img[src*="vdimgck"]').length) {
        unsupportedFeature('drpy_verification_required');
      }
      var self = this;
      var seen = Object.create(null);
      return pdfa(html, 'li')
        .map(function (el) {
          var href = pdfh(el, 'h2 a&&href');
          var m = /\/(\w+\/\w+\/\w+)\/(?:[?#]|$)/.exec(href);
          if (!m || seen[m[1]]) return null;
          seen[m[1]] = true;
          var title = pdfh(el, 'h2 a&&title') || pdfh(el, 'h2 a&&Text');
          if (!title) return null;
          return {
            vod_id: self._catalogUrl('/' + m[1] + '/'),
            vod_name: title,
            vod_pic: pd(el, 'a.pic img&&src', cfg.origin),
            vod_remarks: pdfh(el, 'span.hdtag&&Text')
          };
        })
        .filter(Boolean);
    },

    _detail: function (url) {
      var html = this._get(this._catalogUrl(url));
      var self = this;
      var vod = {
        vod_id: url,
        vod_name: pdfh(html, 'h1.detail-title&&Text').replace(/[《》]/g, '') || pdfh(html, 'div.detail-main-card&&data-pname'),
        vod_pic: pd(html, 'div.detail-poster img&&src', cfg.origin) || pd(html, 'div.detail-main-card&&data-ppic', cfg.origin),
        vod_content: pdfh(html, 'p.detail-des&&Text'),
        vod_play_from: '',
        vod_play_url: ''
      };
      var fieldMap = {
        '类型': 'type_name',
        '导演': 'vod_director',
        '主演': 'vod_actor',
        '地区': 'vod_area',
        '年代': 'vod_year',
        '备注': 'vod_remarks'
      };
      pdfa(html, 'div.message p').forEach(function (para) {
        var labelRaw = pdfh(para, 'span.detail-label&&Text');
        var mappedKey = fieldMap[labelRaw.replace(/[：:\s]/g, '')];
        if (mappedKey) {
          vod[mappedKey] = pdfh(para, 'b&&Text') || pdfh(para, 'p&&Text').replace(labelRaw, '').trim();
        }
      });
      var sources = [];
      var groups = [];
      pdfa(html, 'div.play-card#player_list').forEach(function (card) {
        var lineName = pdfh(card, 'div.card-header span b&&Text').replace(/^.*[：:]\s*/, '');
        var eps = pdfa(card, 'ul.episode-list li > a')
          .map(function (a) {
            var href = pdfh(a, 'a&&href');
            if (!/\/\w+\/\w+\/\w+\/play-\d+-\d+\.html(?:[?#]|$)/.test(href)) return '';
            return pdfh(a, 'a&&Text') + '$' + self._catalogUrl(href);
          })
          .filter(Boolean);
        if (lineName && eps.length) {
          sources.push(lineName);
          groups.push(eps.join('#'));
        }
      });
      vod.vod_play_from = sources.join('$$$');
      vod.vod_play_url = groups.join('$$$');
      return vod;
    },

    _quoted: function (literal) {
      if (literal[0] === '"') return JSON.parse(literal);
      if (literal[0] !== "'" || literal[literal.length - 1] !== "'") throw Error('literal');
      return literal.slice(1, -1).replace(/\\(u[\da-fA-F]{4}|[\\/'"])/g, function (_, esc) {
        return esc[0] === 'u' ? String.fromCharCode(parseInt(esc.slice(1), 16)) : esc;
      });
    },

    _play: function (url) {
      var html = this._get(this._catalogUrl(url));
      var scripts = pdfa(html, 'div > script');
      var mediaUrl = '';
      for (var i = 0; i < scripts.length && !mediaUrl; i++) {
        var code = pdfh(scripts[i], 'script&&Html');
        var re = /(?:^|[;\s])(?:var\s+)?now\s*=\s*(base64(?:decode)?\(\s*['"]?[A-Za-z\d+/_=-]+['"]?\s*\)|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')\s*;/g;
        var m;
        while ((m = re.exec(code)) && !mediaUrl) {
          var expr = m[1];
          var decoded;
          if (/^base64(?:decode)?\(/.test(expr)) {
            var b64 = expr
              .replace(/^base64(?:decode)?\(\s*['"]?/, '')
              .replace(/['"]?\s*\)$/, '')
              .replace(/-/g, '+')
              .replace(/_/g, '/');
            if (b64.length > 8192 || b64.length % 4 === 1) continue;
            while (b64.length % 4) b64 += '=';
            decoded = base64Decode(b64);
          } else {
            try {
              decoded = this._quoted(expr);
            } catch (_) {
              continue;
            }
          }
          if (/^https?:\/\//i.test(decoded)) {
            mediaUrl = this._address(decoded).url;
          } else if (!/^[a-z][a-z\d+.-]*:/i.test(decoded) && /\.m3u8(?:[?#]|$)/i.test(decoded)) {
            mediaUrl = this._address(decoded, cfg.mediaBase).url;
          } else {
            unsupportedFeature('drpy_media_protocol');
          }
        }
      }
      if (!mediaUrl) unsupportedFeature('drpy_media_unresolved');
      return { parse: 0, url: mediaUrl, header: { 'User-Agent': cfg.userAgent } };
    }
  };

  return 'var cfg=' + JSON.stringify(config) + ';\nvar rule=' + encodeJsLiteral(spiderRule) + ';';
};
