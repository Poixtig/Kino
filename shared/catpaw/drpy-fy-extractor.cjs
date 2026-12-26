// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const crypto = require('node:crypto');
const { zipMember, unwrapGuard, Dex, readFtyGuardArtifact, MAX } = require('./drpy-guard-extractor.cjs');

const REVIEWED_ARTIFACTS = Object.freeze({
  '88e67402129e7db92669fb351397ecd4d09709e6c70b577f22a19cfb0ad5f204':
    '141dd6387f9c0334c070c12663b48281153e7e4a3138b423dbadb55aeb9c8247',
  'e7375830bcd065b264239e1f0e7da4c99d75abf71e1b6edf50e225ae8b0f4b7e':
    'f68c170d1f12077550eb3ec912e7ae004a57624f314db0e6280a2b1cc319ba5c',
  'da3f3a7afcfcded4d58d9c3a574dfb5cb2ddcc3db4290b7d8b3a7346f9ee8096':
    '7ae99a034ee2616f0b850ab0c1610d5d4d45d627677fa3e41c8e9809bd4b2a8d',
  '6f88b2001d45018aad4e7293566ef739be92dee85c123db4cc062539973fe799': {
    init: 'e629255d03ab57c08e19d4e31d2a6264b1da02b900c797f54338ff6c2ce814f6',
    headersMethod: 'KJ',
    headers: '9eb3be5e8f254353e700b019f1418b15867568bd2df76537140bd122616c0480',
    resolveMethod: 'Gd',
    resolve: '39424b69961d6d618255a96b86823dae6bb41f2e9ac7be40889a7c7a143ff550'
  }
});

const REVIEWED_PYTHON_SHA = 'cb2ac6239c973bd105be36643d68b1e72d6b8e8c85f29dd8b2428685a4b9de89';
const FY_CLASS_DESC = 'Lcom/github/catvod/spider/Fy;';
const DEFAULT_ROUTE_KEYS = ['co', 'BBA', 'vwnet', 'YYNB', 'qiyi', 'bilibili', 'qq', 'youku'];
const ALL_ROUTE_KEYS = ['co', 'BBA', 'vwnet', 'YYNB', 'JD4K', 'JD2K', 'qiyi', 'bilibili', 'qq', 'youku'];

function rejectInvalid() {
  throw Error('guard_artifact_invalid');
}

function sha256Hex(data) {
  return crypto.createHash('sha256').update(data).digest('hex');
}

function parseHttpUrl(raw) {
  if (typeof raw !== 'string' || !raw || raw.length > 2048 || /[\s\x00-\x1f\x7f\\]/.test(raw)) {
    rejectInvalid();
  }
  let parsed;
  try {
    parsed = new URL(raw);
  } catch (_) {
    rejectInvalid();
  }
  if (
    (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') ||
    !parsed.hostname ||
    parsed.username ||
    parsed.password ||
    parsed.hash
  ) {
    rejectInvalid();
  }
  return parsed;
}

function normalizeConfig(config) {
  if (
    !config ||
    typeof config !== 'object' ||
    Array.isArray(config) ||
    Object.keys(config).sort().join(',') !== 'origin,parserMap,parsers,userAgent'
  ) {
    rejectInvalid();
  }
  const originUrl = parseHttpUrl(config.origin);
  if (
    originUrl.pathname !== '/' ||
    originUrl.search ||
    typeof config.userAgent !== 'string' ||
    !config.userAgent ||
    config.userAgent.length > 512 ||
    /[\r\n\0]/.test(config.userAgent)
  ) {
    rejectInvalid();
  }
  if (
    !Array.isArray(config.parsers) ||
    config.parsers.length !== 2 ||
    !config.parserMap ||
    typeof config.parserMap !== 'object' ||
    Array.isArray(config.parserMap)
  ) {
    rejectInvalid();
  }
  const sortedExpected = [...ALL_ROUTE_KEYS].sort().join(',');
  if (Object.keys(config.parserMap).sort().join(',') !== sortedExpected) {
    rejectInvalid();
  }
  const validateParserUrl = raw => {
    const parsed = parseHttpUrl(raw);
    if (parsed.pathname !== '/player/mplayer.php' || parsed.search) rejectInvalid();
    return parsed.href;
  };
  return {
    origin: originUrl.origin,
    userAgent: config.userAgent,
    parsers: config.parsers.map(validateParserUrl),
    parserMap: Object.fromEntries(ALL_ROUTE_KEYS.map(k => [k, validateParserUrl(config.parserMap[k])]))
  };
}

function buildRouteMap(defaultParser, jdParser) {
  const map = Object.create(null);
  for (const key of DEFAULT_ROUTE_KEYS) map[key] = defaultParser;
  map.JD4K = jdParser;
  map.JD2K = jdParser;
  return map;
}

function extractFromDynamicDex(dex) {
  const methods = dex.classMethods(FY_CLASS_DESC);
  if (!methods) throw Error('guard_artifact_unsupported');

  let origin;
  let userAgent;
  let tag4k;
  let defaultParser;
  let jdParser;
  let tag2k;

  try {
    const initLits = dex.extractMethodLiterals(FY_CLASS_DESC, 'init');
    if (!initLits || initLits.length !== 1) rejectInvalid();
    origin = initLits[0].atUnit.get(0);
    if (typeof origin !== 'string' || !/^https?:\/\//i.test(origin)) {
      const originCandidates = initLits[0].list.filter(item => /^https?:\/\/[^/?#]+\/?$/i.test(item.value));
      if (originCandidates.length !== 1) rejectInvalid();
      origin = originCandidates[0].value;
    }

    const headerCandidates = methods.filter(m => m.sig === 'Ljava/util/Map;()');
    let resolvedUa = null;
    for (const m of headerCandidates) {
      const lits = dex.extractMethodLiterals(FY_CLASS_DESC, m.name)?.find(x => x.sig === m.sig && x.size === m.size);
      if (!lits) continue;
      if (m.name === 'KJ' && lits.atUnit.get(5) === 'User-Agent' && lits.atUnit.has(7)) {
        resolvedUa = lits.atUnit.get(7);
        break;
      }
      const uaIdx = lits.list.findIndex(x => x.value === 'User-Agent');
      if (uaIdx >= 0 && uaIdx + 1 < lits.list.length) {
        resolvedUa = lits.list[uaIdx + 1].value;
        break;
      }
    }
    if (!resolvedUa) rejectInvalid();
    userAgent = resolvedUa;

    const gdLits = dex.extractMethodLiterals(FY_CLASS_DESC, 'Gd') || [];
    const exactGd = gdLits.find(
      item =>
        item.atUnit.get(195) === 'JD4K' &&
        item.atUnit.get(207) === 'JD2K' &&
        item.atUnit.has(201) &&
        item.atUnit.has(203)
    );
    if (exactGd) {
      tag4k = exactGd.atUnit.get(195);
      defaultParser = parseHttpUrl(exactGd.atUnit.get(201)).origin + '/player/mplayer.php';
      jdParser = parseHttpUrl(exactGd.atUnit.get(203)).origin + '/player/mplayer.php';
      tag2k = exactGd.atUnit.get(207);
    } else {
      let located = null;
      for (const m of methods) {
        if (m.sig !== 'Ljava/lang/String;(Ljava/lang/String;Ljava/lang/String;Ljava/util/List;)') continue;
        const ml = dex.extractMethodLiterals(FY_CLASS_DESC, m.name)?.find(x => x.size === m.size);
        if (!ml) continue;
        const idx4k = ml.list.findIndex(x => x.value === 'JD4K');
        const idx2k = ml.list.findIndex(x => x.value === 'JD2K');
        if (idx4k >= 0 && idx2k > idx4k) {
          const urls = ml.list
            .slice(idx4k, idx2k + 1)
            .filter(x => /^https?:\/\/[^?#]+\/player\/mplayer\.php$/i.test(x.value));
          if (urls.length === 2) {
            located = [
              'JD4K',
              parseHttpUrl(urls[0].value).origin + '/player/mplayer.php',
              parseHttpUrl(urls[1].value).origin + '/player/mplayer.php',
              'JD2K'
            ];
            break;
          }
        }
      }
      if (!located) rejectInvalid();
      [tag4k, defaultParser, jdParser, tag2k] = located;
    }
  } catch (err) {
    if (err && err.message === 'invalid_artifact') rejectInvalid();
    throw err;
  }

  if (tag4k !== 'JD4K' || tag2k !== 'JD2K') rejectInvalid();
  return normalizeConfig({
    origin,
    userAgent,
    parserMap: buildRouteMap(defaultParser, jdParser),
    parsers: [defaultParser, jdParser]
  });
}

function extractFy(archiveBytes) {
  if (!Buffer.isBuffer(archiveBytes) || archiveBytes.length === 0 || archiveBytes.length > MAX) {
    rejectInvalid();
  }
  const profile = REVIEWED_ARTIFACTS[sha256Hex(archiveBytes)];
  if (!profile) {
    let dex;
    try {
      ({ reader: dex } = readFtyGuardArtifact(archiveBytes, true));
    } catch (err) {
      if (err && err.message === 'invalid_artifact') rejectInvalid();
      throw err;
    }
    return extractFromDynamicDex(dex);
  }

  const budget = { bytes: 0, entries: 0 };
  let dex;
  try {
    const wrapped = zipMember(archiveBytes, 'assets/ftyshinidie.guard', budget);
    dex = new Dex(zipMember(unwrapGuard(wrapped), 'classes.dex', budget));
  } catch (err) {
    if (err && err.message === 'invalid_artifact') rejectInvalid();
    throw err;
  }

  if (typeof profile === 'object') {
    let origin;
    let userAgent;
    let tag4k;
    let tag2k;
    let defaultParser;
    let jdParser;
    try {
      origin = dex.reviewedLiteralByHash(FY_CLASS_DESC, 'init', profile.init, 0);
      userAgent = dex.reviewedLiteralByHash(FY_CLASS_DESC, profile.headersMethod, profile.headers, 7);
      tag4k = dex.reviewedLiteralByHash(FY_CLASS_DESC, profile.resolveMethod, profile.resolve, 195);
      defaultParser =
        parseHttpUrl(dex.reviewedLiteralByHash(FY_CLASS_DESC, profile.resolveMethod, profile.resolve, 201)).origin +
        '/player/mplayer.php';
      jdParser =
        parseHttpUrl(dex.reviewedLiteralByHash(FY_CLASS_DESC, profile.resolveMethod, profile.resolve, 203)).origin +
        '/player/mplayer.php';
      tag2k = dex.reviewedLiteralByHash(FY_CLASS_DESC, profile.resolveMethod, profile.resolve, 207);
    } catch (err) {
      if (err && err.message === 'invalid_artifact') rejectInvalid();
      throw err;
    }
    if (tag4k !== 'JD4K' || tag2k !== 'JD2K') rejectInvalid();
    return normalizeConfig({
      origin,
      userAgent,
      parserMap: buildRouteMap(defaultParser, jdParser),
      parsers: [defaultParser, jdParser]
    });
  }

  const pySource = dex.reviewedLiteral(FY_CLASS_DESC, 'init', profile, 7);
  if (sha256Hex(pySource) !== REVIEWED_PYTHON_SHA) rejectInvalid();

  const matchSingle = regex => {
    const hits = Array.from(pySource.matchAll(regex));
    if (hits.length !== 1) rejectInvalid();
    return hits[0][1];
  };

  const origin = matchSingle(/^        self\.host = "([^"\r\n]+)"$/gm);
  const userAgent = matchSingle(/^            "User-Agent": "([^"\r\n]+)",$/gm);
  const mapBlock = matchSingle(/^            player_config_map = \{([\s\S]*?)^            \}/gm);
  const parserMap = Object.create(null);
  const pairs = Array.from(mapBlock.matchAll(/'([A-Za-z0-9]+)':\s*\('1',\s*'([^'\r\n]+)'\),/g));
  if (pairs.length !== 10) rejectInvalid();
  for (const [, key, rawUrl] of pairs) {
    if (Object.prototype.hasOwnProperty.call(parserMap, key)) rejectInvalid();
    parserMap[key] = parseHttpUrl(rawUrl).origin + '/player/mplayer.php';
  }
  const listBlock = matchSingle(/^            all_apis = \[([\s\S]*?)^            \]/gm);
  const parsers = Array.from(listBlock.matchAll(/'([^'\r\n]+)',/g), m => m[1]);
  return normalizeConfig({ origin, userAgent, parserMap, parsers });
}

module.exports = { extractFy, normalizeConfig };
