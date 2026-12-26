// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const crypto = require('node:crypto');
const { zipMember, readFtyGuardArtifact, MAX } = require('./drpy-guard-extractor.cjs');

const KNOWN_PROFILES = Object.freeze({
  '88e67402129e7db92669fb351397ecd4d09709e6c70b577f22a19cfb0ad5f204': {
    nativeSha: 'fac9e3937d9928e437ebff79bc5164df418a6adb212494ef21c273579b045dcb',
    mask: 0xb7
  },
  'e7375830bcd065b264239e1f0e7da4c99d75abf71e1b6edf50e225ae8b0f4b7e': {
    nativeSha: 'fac9e3937d9928e437ebff79bc5164df418a6adb212494ef21c273579b045dcb',
    mask: 0xb7
  },
  'da3f3a7afcfcded4d58d9c3a574dfb5cb2ddcc3db4290b7d8b3a7346f9ee8096': {
    nativeSha: 'd5d8adee01e1bdc4c18b445e19ce7c94fb296ca6dce6f18a08786504fc961f01',
    mask: 0x15
  },
  '6f88b2001d45018aad4e7293566ef739be92dee85c123db4cc062539973fe799': {
    nativeSha: 'd5d8adee01e1bdc4c18b445e19ce7c94fb296ca6dce6f18a08786504fc961f01',
    mask: 0x15
  }
});

const ALLOWED_CONFIG_KEYS = new Set([
  'siteUrl',
  'type',
  'categories',
  'rmCategories',
  'searchMode',
  'playUrl'
]);

const ELF_MAGIC_AARCH64 = Buffer.from([0x7f, 0x45, 0x4c, 0x46, 0x02, 0x01, 0x01]);
const KEY_VADDR = 0x19198;
const KEY_LENGTH = 13;

function rejectInvalid() {
  throw Error('guard_artifact_invalid');
}

function sha256Hex(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}

function assertSliceInRange(buf, offset, length) {
  if (
    !Number.isSafeInteger(offset) ||
    !Number.isSafeInteger(length) ||
    offset < 0 ||
    length < 0 ||
    offset + length > buf.length
  ) {
    rejectInvalid();
  }
}

function elfBytes(binary, vaddr, length) {
  if (
    !Buffer.isBuffer(binary) ||
    binary.length > MAX ||
    !Number.isSafeInteger(vaddr) ||
    vaddr < 0 ||
    !Number.isSafeInteger(length) ||
    length < 1 ||
    length > 4096
  ) {
    rejectInvalid();
  }
  assertSliceInRange(binary, 0, 64);
  if (
    !binary.subarray(0, 7).equals(ELF_MAGIC_AARCH64) ||
    binary.readUInt16LE(18) !== 183 ||
    binary.readUInt16LE(52) !== 64
  ) {
    rejectInvalid();
  }
  const phOffset = Number(binary.readBigUInt64LE(32));
  const phEntrySize = binary.readUInt16LE(54);
  const phCount = binary.readUInt16LE(56);
  if (phEntrySize !== 56 || phCount < 1 || phCount > 64) rejectInvalid();
  assertSliceInRange(binary, phOffset, phEntrySize * phCount);

  const fileOffsets = [];
  for (let idx = 0; idx < phCount; idx++) {
    const base = phOffset + idx * phEntrySize;
    if (binary.readUInt32LE(base) !== 1) continue; // PT_LOAD only
    const pOffset = Number(binary.readBigUInt64LE(base + 8));
    const pVaddr = Number(binary.readBigUInt64LE(base + 16));
    const pFileSz = Number(binary.readBigUInt64LE(base + 32));
    const pMemSz = Number(binary.readBigUInt64LE(base + 40));
    assertSliceInRange(binary, pOffset, pFileSz);
    if (
      !Number.isSafeInteger(pVaddr) ||
      !Number.isSafeInteger(pMemSz) ||
      pMemSz < pFileSz ||
      !Number.isSafeInteger(pVaddr + pFileSz)
    ) {
      rejectInvalid();
    }
    if (pVaddr <= vaddr && vaddr + length <= pVaddr + pFileSz) {
      fileOffsets.push(pOffset + (vaddr - pVaddr));
    }
  }
  if (fileOffsets.length !== 1) rejectInvalid();
  assertSliceInRange(binary, fileOffsets[0], length);
  return Buffer.from(binary.subarray(fileOffsets[0], fileOffsets[0] + length));
}

function rc4(payload, key) {
  if (
    !Buffer.isBuffer(payload) ||
    !Buffer.isBuffer(key) ||
    key.length < 1 ||
    key.length > 256 ||
    payload.length > 65536
  ) {
    rejectInvalid();
  }
  const sbox = new Uint8Array(256);
  for (let i = 0; i < 256; i++) sbox[i] = i;
  let j = 0;
  for (let i = 0; i < 256; i++) {
    j = (j + sbox[i] + key[i % key.length]) & 0xff;
    const tmp = sbox[i];
    sbox[i] = sbox[j];
    sbox[j] = tmp;
  }
  const output = Buffer.alloc(payload.length);
  let i = 0;
  j = 0;
  for (let k = 0; k < payload.length; k++) {
    i = (i + 1) & 0xff;
    j = (j + sbox[i]) & 0xff;
    const tmp = sbox[i];
    sbox[i] = sbox[j];
    sbox[j] = tmp;
    output[k] = payload[k] ^ sbox[(sbox[i] + sbox[j]) & 0xff];
  }
  return output;
}

function parseHttpUrl(raw) {
  if (typeof raw !== 'string' || !raw || raw.length > 4096 || /[\x00-\x20\x7f\\]/.test(raw)) {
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

function normalizeConfig(rawConfig) {
  if (
    !rawConfig ||
    typeof rawConfig !== 'object' ||
    Array.isArray(rawConfig) ||
    Object.keys(rawConfig).some(k => !ALLOWED_CONFIG_KEYS.has(k))
  ) {
    rejectInvalid();
  }
  const apiUrl = parseHttpUrl(rawConfig.siteUrl);
  const apiType = rawConfig.type === undefined ? 4 : rawConfig.type;
  if (apiType !== 1 && apiType !== 4) rejectInvalid();

  const readCategoryList = field => {
    const list = rawConfig[field];
    if (list === undefined) return null;
    if (
      !Array.isArray(list) ||
      list.length > 256 ||
      list.some(item => typeof item !== 'string' || !item || item.length > 256 || /[\x00-\x1f\x7f]/.test(item))
    ) {
      rejectInvalid();
    }
    return Array.from(new Set(list));
  };

  let searchBase = '';
  if (rawConfig.searchMode !== undefined && rawConfig.searchMode !== '') {
    if (typeof rawConfig.searchMode !== 'string' || !rawConfig.searchMode.startsWith('web&')) {
      rejectInvalid();
    }
    const searchUrl = parseHttpUrl(rawConfig.searchMode.slice(4));
    if (searchUrl.search || !searchUrl.pathname.endsWith('/')) rejectInvalid();
    searchBase = searchUrl.href;
  }

  const playUrl =
    rawConfig.playUrl === undefined || rawConfig.playUrl === ''
      ? ''
      : parseHttpUrl(rawConfig.playUrl).href;

  return {
    origin: apiUrl.origin,
    api: apiUrl.href,
    type: apiType,
    categories: readCategoryList('categories'),
    excludedCategories: readCategoryList('rmCategories'),
    searchBase,
    playUrl,
    userAgent: 'Mozilla/5.0'
  };
}

/**
 * Strict RFC 3629 UTF-8 decoder without ICU TextDecoder dependency.
 */
function decodeUtf8Fatal(bytes) {
  if (!Buffer.isBuffer(bytes) || bytes.length > 65536) rejectInvalid();
  const codeUnits = [];
  let pos = 0;
  while (pos < bytes.length) {
    const lead = bytes[pos];
    if (lead < 0x80) {
      codeUnits.push(lead);
      pos += 1;
    } else if (lead >= 0xc2 && lead <= 0xdf) {
      if (pos + 1 >= bytes.length) rejectInvalid();
      const b1 = bytes[pos + 1];
      if ((b1 & 0xc0) !== 0x80) rejectInvalid();
      codeUnits.push(((lead & 0x1f) << 6) | (b1 & 0x3f));
      pos += 2;
    } else if (lead >= 0xe0 && lead <= 0xef) {
      if (pos + 2 >= bytes.length) rejectInvalid();
      const b1 = bytes[pos + 1];
      const b2 = bytes[pos + 2];
      if ((b1 & 0xc0) !== 0x80 || (b2 & 0xc0) !== 0x80) rejectInvalid();
      if ((lead === 0xe0 && b1 < 0xa0) || (lead === 0xed && b1 >= 0xa0)) rejectInvalid();
      codeUnits.push(((lead & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
      pos += 3;
    } else if (lead >= 0xf0 && lead <= 0xf4) {
      if (pos + 3 >= bytes.length) rejectInvalid();
      const b1 = bytes[pos + 1];
      const b2 = bytes[pos + 2];
      const b3 = bytes[pos + 3];
      if ((b1 & 0xc0) !== 0x80 || (b2 & 0xc0) !== 0x80 || (b3 & 0xc0) !== 0x80) rejectInvalid();
      if ((lead === 0xf0 && b1 < 0x90) || (lead === 0xf4 && b1 >= 0x90)) rejectInvalid();
      const cp =
        (((lead & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f)) - 0x10000;
      codeUnits.push(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
      pos += 4;
    } else {
      rejectInvalid();
    }
  }
  const segments = [];
  for (let i = 0; i < codeUnits.length; i += 4096) {
    segments.push(String.fromCharCode(...codeUnits.slice(i, i + 4096)));
  }
  return segments.join('');
}

function decodeShiftedExt(ext, key) {
  if (
    typeof ext !== 'string' ||
    ext.length === 0 ||
    ext.length > 16384 ||
    ext.length % 4 !== 0 ||
    !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(ext)
  ) {
    rejectInvalid();
  }
  const raw = Buffer.from(ext, 'base64');
  if (raw.toString('base64') !== ext) rejectInvalid();
  const decoded = decodeUtf8Fatal(rc4(raw, key));
  const chars = new Array(decoded.length);
  for (let i = 0; i < decoded.length; i++) {
    chars[i] = String.fromCharCode((decoded.charCodeAt(i) - 2) & 0xffff);
  }
  return chars.join('');
}

function decodeT4Ext(ext, key) {
  const jsonText = decodeShiftedExt(ext, key);
  let parsed;
  try {
    parsed = JSON.parse(jsonText);
  } catch (_) {
    rejectInvalid();
  }
  return normalizeConfig(parsed);
}

function extractT4(archiveBytes, ext) {
  if (!Buffer.isBuffer(archiveBytes) || archiveBytes.length === 0 || archiveBytes.length > MAX) {
    rejectInvalid();
  }
  const profile = KNOWN_PROFILES[sha256Hex(archiveBytes)];
  let nativeLib;
  let xorMask;
  if (profile) {
    nativeLib = zipMember(archiveBytes, 'assets/ftyguard_v8.so');
    if (nativeLib.length !== 102440 || sha256Hex(nativeLib) !== profile.nativeSha) {
      throw Error('guard_artifact_integrity');
    }
    xorMask = profile.mask;
  } else {
    try {
      const artifact = readFtyGuardArtifact(archiveBytes, false);
      nativeLib = artifact.native;
      xorMask = artifact.mask;
    } catch (err) {
      if (err && err.message === 'invalid_artifact') rejectInvalid();
      throw err;
    }
  }
  const maskedKey = elfBytes(nativeLib, KEY_VADDR, KEY_LENGTH);
  const rc4Key = Buffer.from(maskedKey.map(b => b ^ xorMask));
  return decodeT4Ext(ext, rc4Key);
}

module.exports = {
  extractT4,
  decodeT4Ext,
  decodeShiftedExt,
  decodeUtf8Fatal,
  normalizeConfig,
  elfBytes,
  rc4
};
