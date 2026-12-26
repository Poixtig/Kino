// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const crypto = require('node:crypto');
const { zipMember, unwrapGuard, Dex, readFtyGuardArtifact, MAX } = require('./drpy-guard-extractor.cjs');
const { elfBytes, decodeShiftedExt } = require('./drpy-t4-extractor.cjs');

const TARGET_CLASS = 'Lcom/github/catvod/spider/AppTT;';
const NATIVE_SIZE = 102440;
const KEY_ELF_OFFSET = 0x19198;
const KEY_ELF_LEN = 13;

const KNOWN_PROFILES = {
  '88e67402129e7db92669fb351397ecd4d09709e6c70b577f22a19cfb0ad5f204': {
    nativeSha: 'fac9e3937d9928e437ebff79bc5164df418a6adb212494ef21c273579b045dcb',
    mask: 0xb7,
    methods: {
      '<init>': '297b351dfa02bd7dce8b68a809a285dd24a407220326672174f694d68cee8d3c',
      yq: '6979c6a5f870a1ab1e8f864c11a4431f5008b8b65579a5195b352bf14f2a93a5',
    },
    clinit: '373a4dd60ed4235b57eb331c00fb804c71b3ed2cbf4cd8f44016fd24cbcff7fb',
    count: 726,
    ua: [0, 21, 2548],
    signKey: [73, 38, 3051],
  },
  'e7375830bcd065b264239e1f0e7da4c99d75abf71e1b6edf50e225ae8b0f4b7e': {
    nativeSha: 'fac9e3937d9928e437ebff79bc5164df418a6adb212494ef21c273579b045dcb',
    mask: 0xb7,
    methods: {
      '<init>': 'd491883dce8e8bdbcede7dae9731e25dc4e1c75568b1a7241d5dc2a9d83afaf6',
      yq: 'da0daf12bc489a7ff502c0022b30353bceb9d2327f5416faa13887a271e2b24b',
    },
    clinit: 'd3a5b53dc5e0400c08c0d3f8b3b34fb9f5e4bc5ac8d45bc2356a245c01244476',
    count: 726,
    ua: [0, 21, 2843],
    signKey: [73, 38, 900],
  },
  'da3f3a7afcfcded4d58d9c3a574dfb5cb2ddcc3db4290b7d8b3a7346f9ee8096': {
    nativeSha: 'd5d8adee01e1bdc4c18b445e19ce7c94fb296ca6dce6f18a08786504fc961f01',
    mask: 0x15,
    methods: {
      '<init>': '5693eba2ed2f7327f4b1f4c956753cbfd4302908208df2f8f951733dfd6a741b',
      yq: '9112600e4100b4cd3875bbbeb0136b389f06585bc96f812581d9a1a293e12723',
    },
    clinit: '2d6c16ed470233a2957af5694681177a014d46367feb587c2e5648d354370872',
    count: 726,
    ua: [0, 21, 2088],
    signKey: [73, 38, 602],
  },
  '6f88b2001d45018aad4e7293566ef739be92dee85c123db4cc062539973fe799': {
    nativeSha: 'd5d8adee01e1bdc4c18b445e19ce7c94fb296ca6dce6f18a08786504fc961f01',
    mask: 0x15,
    methods: {
      '<init>': '3f970906b7eb4f2deceecd714b7ad044946a9700fb1e5c8bfe2c419c36ce3767',
      yq: '6779524e53241c77dda4ef5613c95317eb774a3b9773c71ffafa0e45233b36a6',
    },
    clinit: 'b10c18a67e0e922902a05e0d2783ca1a29a3f833786f838a7541a6979d43af8d',
    count: 726,
    ua: [0, 21, 2168],
    signKey: [73, 38, 2271],
  },
};

function abortInvalid() {
  throw new Error('guard_artifact_invalid');
}

function sha256Hex(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}

function parseEndpoint(raw) {
  if (typeof raw !== 'string' || !raw || raw.length > 2048 || /[\x00-\x20\x7f\\]/.test(raw)) {
    abortInvalid();
  }
  let url;
  try {
    url = new URL(raw);
  } catch (_) {
    abortInvalid();
  }
  if (
    (url.protocol !== 'http:' && url.protocol !== 'https:') ||
    !url.hostname ||
    url.username ||
    url.password ||
    url.search ||
    url.hash
  ) {
    abortInvalid();
  }
  return url;
}

function normalizeConfig(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) abortInvalid();
  const keySig = Object.keys(raw).sort().join(',');
  if (keySig !== 'api,signKey,userAgent' && keySig !== 'api,origin,signKey,userAgent') {
    abortInvalid();
  }
  if (typeof raw.api !== 'string') abortInvalid();
  const parsedApi = parseEndpoint(raw.api.trim());
  if (raw.origin !== undefined && raw.origin !== parsedApi.origin) abortInvalid();
  if (typeof raw.signKey !== 'string' || !/^[\x21-\x7e]{8,128}$/.test(raw.signKey)) abortInvalid();
  if (
    typeof raw.userAgent !== 'string' ||
    !raw.userAgent ||
    raw.userAgent.length > 512 ||
    /[\r\n\0]/.test(raw.userAgent)
  ) {
    abortInvalid();
  }
  return {
    origin: parsedApi.origin,
    api: parsedApi.origin + parsedApi.pathname.replace(/\/+$/, ''),
    signKey: raw.signKey,
    userAgent: raw.userAgent,
  };
}

function decodeXorSlice(table, start, len, mask) {
  return String.fromCharCode(...table.slice(start, start + len).map(v => v ^ mask));
}

function extractAppTT(bytes, ext) {
  if (!Buffer.isBuffer(bytes) || !bytes.length || bytes.length > MAX) abortInvalid();
  const profile = KNOWN_PROFILES[sha256Hex(bytes)];
  let nativeBuf;
  let mask;
  let signKey;
  let userAgent;

  if (profile) {
    nativeBuf = zipMember(bytes, 'assets/ftyguard_v8.so');
    if (nativeBuf.length !== NATIVE_SIZE || sha256Hex(nativeBuf) !== profile.nativeSha) {
      throw new Error('guard_artifact_integrity');
    }
    mask = profile.mask;
    const budget = { bytes: 0, entries: 0 };
    const dex = new Dex(zipMember(unwrapGuard(zipMember(bytes, 'assets/ftyshinidie.guard', budget)), 'classes.dex', budget));
    for (const [method, hash] of Object.entries(profile.methods)) {
      dex.reviewedCode(TARGET_CLASS, method, hash);
    }
    const shorts = dex.reviewedShortArray(TARGET_CLASS, profile.clinit, 'short', 10, profile.count);
    signKey = decodeXorSlice(shorts, profile.signKey[0], profile.signKey[1], profile.signKey[2]);
    userAgent = decodeXorSlice(shorts, profile.ua[0], profile.ua[1], profile.ua[2]);
  } else {
    let reader;
    try {
      ({ native: nativeBuf, mask, reader } = readFtyGuardArtifact(bytes, true));
    } catch (err) {
      if (err && err.message === 'invalid_artifact') abortInvalid();
      throw err;
    }
    const extracted = reader.extractXorConstants(TARGET_CLASS);
    if (!extracted) throw new Error('guard_artifact_unsupported');
    const uaMask = extracted.maskBySlice.get('0:21');
    const signMask = extracted.maskBySlice.get('73:38');
    if (uaMask === undefined || signMask === undefined) abortInvalid();
    userAgent = decodeXorSlice(extracted.values, 0, 21, uaMask);
    signKey = decodeXorSlice(extracted.values, 73, 38, signMask);
  }

  const keyBytes = elfBytes(nativeBuf, KEY_ELF_OFFSET, KEY_ELF_LEN).map(b => b ^ mask);
  const api = decodeShiftedExt(ext, keyBytes).trim();
  return normalizeConfig({ api, signKey, userAgent });
}

module.exports = { extractAppTT, normalizeConfig };
