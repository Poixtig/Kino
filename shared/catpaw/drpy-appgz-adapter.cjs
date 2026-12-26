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

const REQUIRED_HEADERS = ['User-Agent', 'Version', 'PackageName', 'Ver', 'api-ver', 'code'];
const REQUIRED_KEYS = ['privateKey', 'publicKey', 'signatureSuffix', 'utdidKey'];

function validateConfig(config) {
  if (!config || typeof config.origin !== 'string') throw new Error('endpoint configuration required');
  const parsed = new URL(config.origin);
  if (
    (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') ||
    parsed.username ||
    parsed.password ||
    parsed.pathname !== '/' ||
    parsed.search ||
    parsed.hash
  ) {
    throw new Error('endpoint configuration required');
  }
  for (const field of REQUIRED_KEYS) {
    if (typeof config[field] !== 'string' || !config[field] || config[field].length > 2048) {
      throw new Error('protocol configuration required');
    }
  }
  if (
    !config.headers ||
    Object.keys(config.headers).length !== REQUIRED_HEADERS.length ||
    REQUIRED_HEADERS.some(
      k => typeof config.headers[k] !== 'string' || !config.headers[k] || config.headers[k].length > 256 || /[\r\n\0]/.test(config.headers[k]),
    )
  ) {
    throw new Error('protocol headers required');
  }
  return { ...config, origin: parsed.origin };
}

function buildFilterMap() {
  const areas = ['中国大陆', '中国香港', '中国台湾', '美国', '日本', '韩国', '泰国', '印度', '其他'];
  const years = Array.from({ length: 17 }, (_, i) => String(2026 - i)).concat(['2009~2000', '90年代', '80年代']);
  const toOpts = list => [{ n: '全部', v: '' }, ...list.map(v => ({ n: v, v }))];
  const map = {};
  for (const cid of ['1', '2', '3', '4']) {
    map[cid] = [
      { name: '地区', key: 'area', value: toOpts(cid === '4' ? ['中国大陆', '美国', '日本', '其他'] : areas) },
      { name: '年份', key: 'year', value: toOpts(cid === '3' ? years.slice(0, 7).concat(['更早']) : cid === '4' ? years.concat(['更早']) : years) },
    ];
  }
  return map;
}

module.exports = function buildAppgzRule(config) {
  const cfg = validateConfig(config);
  const rule = {
    title: 'Appgz',
    host: cfg.origin,
    homeUrl: '/',
    url: '/category/fyclass/fypage',
    detailUrl: '/detail/fyid',
    searchUrl: '/search?wd=**',
    class_name: '电影&电视剧&动漫&综艺',
    class_url: '1&2&4&3',
    filter: buildFilterMap(),
    filterable: 1,
    searchable: 2,
    quickSearch: 1,
    limit: 30,
    timeout: 15000,
    headers: cfg.headers,
    预处理: 'js:rule._init();',
    推荐: 'js:VODS=rule._home();',
    一级: 'js:VODS=rule._category(MY_CATE,MY_PAGE,MY_FL);',
    搜索: 'js:VODS=rule._search(KEY,MY_PAGE);',
    二级: 'js:VOD=rule._detail(orId);',
    play_parse: true,
    lazy: 'js:input=rule._play(input);',
    _random: function () {
      var bytes = new Uint8Array(8);
      crypto.getRandomValues(bytes);
      return Array.prototype.map.call(bytes, function (b) { return ('0' + b.toString(16)).slice(-2); }).join('').toUpperCase();
    },
    _hash: function (str) {
      var h = 0;
      for (var i = 0; i < str.length; i++) h = (Math.imul(h, 31) + str.charCodeAt(i)) | 0;
      return h;
    },
    _init: function () {
      this._key = this._random();
      this._iv = this._random();
      var cached = local.get('appgz-v1', 'device');
      if (
        cached && typeof cached === 'object' &&
        /^[A-F0-9]{40}$/.test(cached.new_key) &&
        /^[A-Za-z0-9+/]{24}$/.test(cached.old_key) &&
        typeof cached.token === 'string' && cached.token.length <= 4096
      ) {
        this._state = cached;
        return;
      }
      var seed = this._random();
      var rnd = parseInt(this._random().slice(0, 8), 16);
      var h = this._hash(seed);
      var wa = CryptoJS.lib.WordArray.create(
        [Math.floor(Date.now() / 1000), rnd, 0x03000000 | ((h >>> 16) & 0xffff), (h & 0xffff) << 16],
        14,
      );
      var macHash = this._hash(CryptoJS.HmacSHA1(wa, cfg.utdidKey).toString(CryptoJS.enc.Base64));
      wa.concat(CryptoJS.lib.WordArray.create([macHash], 4));
      this._state = {
        new_key: CryptoJS.SHA1(seed + this._random()).toString().toUpperCase(),
        old_key: wa.toString(CryptoJS.enc.Base64),
        token: '',
        registrationAttempted: false,
      };
      this._save();
    },
    _save: function () {
      local.set('appgz-v1', 'device', this._state);
    },
    _decode: function (envelope) {
      if (!envelope || Number(envelope.code) !== 200) unsupportedFeature('drpy_source_unavailable');
      var data = envelope.data;
      try {
        if (!data || typeof data.keys !== 'string' || typeof data.response_key !== 'string') throw new Error();
        var keys = JSON.parse(
          CryptoJS.enc.Base64.parse(rsaPkcs1('decrypt', cfg.privateKey, data.keys)).toString(CryptoJS.enc.Utf8),
        );
        if (!keys || typeof keys.key !== 'string' || typeof keys.iv !== 'string' || !/^[\x20-\x7e]{16}$/.test(keys.key) || !/^[\x20-\x7e]{16}$/.test(keys.iv)) {
          throw new Error();
        }
        var hex = data.response_key.replace(/\\/g, '');
        if (!hex || hex.length > 2 * 1024 * 1024 || hex.length % 32 !== 0 || !/^[a-f0-9]+$/i.test(hex)) {
          throw new Error();
        }
        var plain = CryptoJS.AES.decrypt(
          { ciphertext: CryptoJS.enc.Hex.parse(hex) },
          CryptoJS.enc.Utf8.parse(keys.key),
          { iv: CryptoJS.enc.Utf8.parse(keys.iv), mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.NoPadding },
        );
        var byteAt = function (idx) { return (plain.words[idx >>> 2] >>> (24 - (idx % 4) * 8)) & 0xff; };
        var pad = byteAt(plain.sigBytes - 1);
        if (pad < 1 || pad > 16 || plain.sigBytes < pad) throw new Error();
        for (var i = plain.sigBytes - pad; i < plain.sigBytes; i++) {
          if (byteAt(i) !== pad) throw new Error();
        }
        plain.sigBytes -= pad;
        plain.clamp();
        var parsed = JSON.parse(plain.toString(CryptoJS.enc.Utf8));
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new Error();
        return parsed;
      } catch (e) {
        unsupportedFeature('drpy_source_response');
      }
    },
    _api: function (path, payload, tokenOverride) {
      var allowList = [
        '/App/Authentication/Device/signUp',
        '/App/Authentication/Device/signIn',
        '/App/IndexList/index',
        '/App/IndexList/indexList',
        '/App/Index/findMoreVod',
        '/App/IndexPlay/playInfo',
        '/App/Resource/Vurl/show',
        '/App/Resource/VurlDetail/showOne',
      ];
      if (allowList.indexOf(path) < 0) unsupportedFeature('drpy_source_response');
      var tok = tokenOverride === undefined ? this._state.token : tokenOverride;
      var ts = String(Math.floor(Date.now() / 1000));
      var encKeys = rsaPkcs1(
        'encrypt',
        cfg.publicKey,
        CryptoJS.enc.Utf8.parse(JSON.stringify({ iv: this._iv, key: this._key })).toString(CryptoJS.enc.Base64),
      );
      var encBody = CryptoJS.AES.encrypt(
        JSON.stringify(payload),
        CryptoJS.enc.Utf8.parse(this._key),
        { iv: CryptoJS.enc.Utf8.parse(this._iv), mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.Pkcs7 },
      ).ciphertext.toString().toUpperCase();
      var sigSrc = 'token_id=,token=' + tok + ',phone_type=1,request_key=' + encBody + ',app_id=1,time=' + ts + ',keys=' + encKeys + cfg.signatureSuffix;
      var form = {
        token: tok,
        token_id: '',
        phone_type: '1',
        time: ts,
        phone_model: 'oneplus-hd1900',
        keys: encKeys,
        request_key: encBody,
        signature: CryptoJS.MD5(sigSrc).toString().toUpperCase(),
        app_id: '1',
        ad_version: '1',
      };
      var encodedForm = Object.keys(form).map(function (k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(form[k]);
      }).join('&');
      var headers = Object.assign({}, cfg.headers, {
        'Content-Type': 'application/x-www-form-urlencoded',
        Referer: cfg.origin,
      });
      var resp;
      try {
        resp = req(cfg.origin + path, { method: 'POST', body: encodedForm, headers: headers, redirect: 0, timeout: 15000 });
      } catch (err) {
        unsupportedFeature(/^drpy_[a-z_]+$/.test(err.message) ? err.message : 'drpy_source_unavailable');
      }
      if (resp.code !== 200) unsupportedFeature('drpy_source_unavailable');
      var doc;
      try {
        doc = JSON.parse(resp.content);
      } catch (e) {
        unsupportedFeature('drpy_source_response');
      }
      return this._decode(doc);
    },
    _login: function () {
      if (this._state.token) return;
      var payload = { old_key: this._state.old_key, new_key: this._state.new_key };
      var isSignUp = !this._state.registrationAttempted;
      if (isSignUp) {
        this._state.registrationAttempted = true;
        this._save();
        payload.phone_type = 1;
        payload.code = '';
      }
      var res = this._api('/App/Authentication/Device/' + (isSignUp ? 'signUp' : 'signIn'), payload, '');
      if (typeof res.token !== 'string' || !res.token || res.token.length > 4096) {
        unsupportedFeature('drpy_authentication_required');
      }
      this._state.token = res.token;
      this._save();
    },
    _rows: function (doc) {
      if (!doc || !Array.isArray(doc.list)) unsupportedFeature('drpy_source_response');
      return doc.list;
    },
    _id: function (val) {
      var s = String(val);
      if (!/^\d{1,20}$/.test(s)) unsupportedFeature('drpy_source_response');
      return s;
    },
    _card: function (row, fromHome) {
      var name = fromHome ? row.c_name : row.vod_name;
      if (typeof name !== 'string' || !name) return null;
      return {
        vod_id: this._id(row.vod_id),
        vod_name: name,
        vod_pic: String((fromHome ? row.c_pic : row.vod_pic) || ''),
        vod_remarks: String((fromHome ? row.new_continue : row.vod_scroe) || ''),
        vod_actor: String(row.vod_actor || ''),
        vod_director: String(row.vod_director || ''),
      };
    },
    _home: function () {
      var groups = this._rows(this._api('/App/IndexList/index', { pid: '1' }));
      var self = this;
      var out = [];
      groups.forEach(function (g) {
        if (typeof g.type === 'string' && g.type.indexOf('热门推荐') !== -1) {
          self._rows(g).forEach(function (row) {
            var card = self._card(row, true);
            if (card) out.push(card);
          });
        }
      });
      return out;
    },
    _category: function (cid, page, fl) {
      var key = String(cid);
      var subMap = { '1': '5', '2': '12', '3': '22', '4': '30' };
      var sub = subMap[key];
      if (!sub || !/^\d+$/.test(String(page)) || Number(page) < 1) {
        unsupportedFeature('drpy_filter_not_supported');
      }
      var chosen = { area: '0', year: '0' };
      var defs = this.filter[key];
      Object.keys(fl || {}).forEach(function (fk) {
        var fv = String(fl[fk] || '').trim();
        if (!fv || fv === '全部') return;
        var field = defs.filter(function (d) { return d.key === fk; })[0];
        if (!field) unsupportedFeature('drpy_filter_not_supported');
        var opt = field.value.filter(function (o) { return o.v === fv || o.n === fv; })[0];
        if (!opt) unsupportedFeature('drpy_filter_not_supported');
        chosen[fk] = opt.v || '0';
      });
      this._login();
      var self = this;
      return this._rows(this._api('/App/IndexList/indexList', {
        area: chosen.area,
        sub: sub,
        year: chosen.year,
        pageSize: '30',
        sort: 'd_id',
        page: String(page),
        tid: key,
      })).map(function (r) { return self._card(r, false); }).filter(Boolean);
    },
    _search: function (kw, page) {
      if (Number(page) > 1) return [];
      if (typeof kw !== 'string' || !kw || kw.length > 256) unsupportedFeature('drpy_source_response');
      this._login();
      var self = this;
      return this._rows(this._api('/App/Index/findMoreVod', { keywords: kw, order_val: '1' }))
        .filter(function (r) { return typeof r.vod_name === 'string' && r.vod_name.indexOf(kw) !== -1; })
        .map(function (r) { return self._card(r, false); })
        .filter(Boolean);
    },
    _params: function (queryStr) {
      if (typeof queryStr !== 'string' || queryStr.length > 4096) unsupportedFeature('drpy_media_unresolved');
      var pairs = queryStr.split('?').pop().split('&');
      var out = {};
      var allowed = ['vod_d_id', 'vurl_id', 'domain_type', 'resolution', 'type'];
      pairs.forEach(function (pair) {
        var eq = pair.indexOf('=');
        if (eq < 0) return;
        var k = pair.slice(0, eq);
        var v;
        try {
          v = decodeURIComponent(pair.slice(eq + 1));
        } catch (e) {
          unsupportedFeature('drpy_media_unresolved');
        }
        if (allowed.indexOf(k) < 0) return;
        if (Object.prototype.hasOwnProperty.call(out, k) || !v || v.length > 128 || /[\x00-\x1f#$&]/.test(v)) {
          unsupportedFeature('drpy_media_unresolved');
        }
        out[k] = v;
      });
      if (Object.keys(out).length !== 5) unsupportedFeature('drpy_media_unresolved');
      return {
        domain_type: out.domain_type,
        vod_id: this._id(out.vod_d_id),
        type: out.type,
        resolution: out.resolution,
        vurl_id: out.vurl_id,
      };
    },
    _detail: function (rawId) {
      var id = this._id(rawId);
      this._login();
      var info = this._api('/App/IndexPlay/playInfo', {
        token_id: '',
        vod_id: id,
        mobile_time: String(Math.floor(Date.now() / 1000)),
        token: this._state.token,
      }).vodInfo;
      if (!info || typeof info !== 'object' || !info.vod_name) unsupportedFeature('drpy_source_response');
      var self = this;
      var eps = this._rows(this._api('/App/Resource/Vurl/show', { vurl_cloud_id: '2', vod_d_id: id })).map(function (row) {
        var playObj = row.play || {};
        var param = '';
        ['1080', '720', '480'].some(function (q) {
          if (playObj[q] && typeof playObj[q].param === 'string' && playObj[q].param) {
            param = playObj[q].param;
            return true;
          }
          return false;
        });
        if (!param) return '';
        var label = String(row.title || '').replace(/[#$]/g, ' ');
        return label + '$' + base64Encode(JSON.stringify(self._params(param)));
      }).filter(Boolean);
      if (!eps.length) unsupportedFeature('drpy_media_unresolved');
      return {
        vod_id: id,
        vod_name: String(info.vod_name),
        vod_pic: String(info.vod_pic || ''),
        vod_year: String(info.vod_year || ''),
        vod_area: String(info.vod_area || ''),
        vod_remarks: String(info.vod_title || ''),
        vod_actor: String(info.vod_actor || ''),
        vod_director: String(info.vod_director || ''),
        vod_content: '内详',
        vod_play_from: '专线播放',
        vod_play_url: eps.join('#'),
      };
    },
    _play: function (raw) {
      var reqObj;
      try {
        reqObj = JSON.parse(raw);
      } catch (e) {
        unsupportedFeature('drpy_media_unresolved');
      }
      if (
        !reqObj ||
        typeof reqObj !== 'object' ||
        Object.keys(reqObj).sort().join(',') !== 'domain_type,resolution,type,vod_id,vurl_id'
      ) {
        unsupportedFeature('drpy_media_unresolved');
      }
      Object.keys(reqObj).forEach(function (k) {
        if (typeof reqObj[k] !== 'string' || !reqObj[k] || reqObj[k].length > 128 || /[\x00-\x1f]/.test(reqObj[k])) {
          unsupportedFeature('drpy_media_unresolved');
        }
      });
      this._id(reqObj.vod_id);
      this._login();
      var mediaUrl = this._api('/App/Resource/VurlDetail/showOne', reqObj).url;
      if (
        typeof mediaUrl !== 'string' ||
        mediaUrl.length > 8192 ||
        /[\x00-\x20\x7f\\]/.test(mediaUrl) ||
        !/^https?:\/\/[^/?#@]+(?:[/?#]|$)/i.test(mediaUrl)
      ) {
        unsupportedFeature('drpy_media_protocol');
      }
      try {
        mediaUrl = joinUrl(cfg.origin, mediaUrl);
      } catch (e) {
        unsupportedFeature('drpy_media_protocol');
      }
      var pathPart = /^https?:\/\/[^/?#]+([^?#]*)/i.exec(mediaUrl)[1].replace(/\/+$/, '').toLowerCase();
      if (pathPart.endsWith('/hls/index.m3u8')) {
        unsupportedFeature('drpy_authentication_required');
      }
      return { parse: 0, url: mediaUrl, header: { 'User-Agent': 'Lavf/57.83.100' } };
    },
  };

  return 'var cfg=' + JSON.stringify(cfg) + ';\nvar rule=' + encodeRuleValue(rule) + ';';
};
