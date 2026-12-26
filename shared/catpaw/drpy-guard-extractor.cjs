// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const crypto = require('node:crypto');
const zlib = require('node:zlib');

const MAX = 16 * 1024 * 1024;

const FTY_NATIVE_MASKS = Object.freeze({
  'd5d8adee01e1bdc4c18b445e19ce7c94fb296ca6dce6f18a08786504fc961f01': 0x15,
  'fac9e3937d9928e437ebff79bc5164df418a6adb212494ef21c273579b045dcb': 0xb7
});

const KNOWN_PROFILES = {
  '88e67402129e7db92669fb351397ecd4d09709e6c70b577f22a19cfb0ad5f204': {
    auete: {
      init: 'dacfe382fff4030441f2b81c37ba98fb5999cba25211b75851dee8b0a06245bc',
      player: '1217b0f480e8c7f0bcc1f8eac2168706ff85f0954ffe956cc399027785fd3c6f'
    },
    bttwoo: {
      init: 'b896ca9f25e8ea4cd786baf4b3ba84dadcb155f2659c5de1ed760179b06632cd',
      encodePlayKey: '450b78890c547603e2c633a10463959ded6f3764bef71c3733b21d8bb06a0a60',
      clinit: '0dedbc3c6c01b50c63f6e5032d08f2ff86e183efbbce52f64def41eb4a4b1d6e',
      headerClass: 'Lcom/github/catvod/spider/merge/x5;',
      headerClinit: '165116febeb25cc854103a354b005eb92f4a25dd766570abc6687a6ca6e11b25',
      headerCount: 1682,
      originMask: 2256,
      playKeyMask: 1841,
      userAgentMask: 2657
    },
    appgz: {
      methods: {
        '<init>': 'ab57f6f97defeef1829f2b0435ba2fdb47d364ba647d484318a973efbe4d4a87',
        'N': '560778016a320e768437d9cbc71847a818b442b78e2f8ba038ae423e6a5f615d',
        'tF': 'bf87fb15255e12f8e505009a98e262e15088e5dff093140366bb1be87ac9230b',
        'init': '83583414c8cc0f739ec5bd649ed9a1e339053d539a76f3cb96a38aceef88e707',
        'playerContent': 'dc332b898d7502a55ce37e87fa15f284d89958786aa9383d12e97cc20122c519'
      },
      clinit: '2c9dea916ed74561ca468d8a09d592e52863990f2a864798c13233dbf6fa3f6f',
      count: 3104,
      origin: [1206, 24, 959],
      privateKey: [16, 848, 2579],
      publicKey: [864, 216, 659],
      signatureSuffix: [1508, 36, 456],
      utdidKey: [1857, 44, 3141],
      ua: [1090, 13, 2926],
      version: [1110, 7, 429],
      pkg: [1128, 44, 848],
      ver: [1175, 7, 2409],
      code: [1193, 6, 1123]
    }
  },
  'e7375830bcd065b264239e1f0e7da4c99d75abf71e1b6edf50e225ae8b0f4b7e': {
    auete: {
      init: '3841e63ceeae29689e3b5d5b7f92b4d8177278dad5084818c2476df489128c17',
      player: '80e9d52800eae7b12c2278b2dd00e1d4677252d677e9185b594ef23ecd53b6b8'
    },
    bttwoo: {
      init: 'c47d9c1c569855288c1bf15c852120bb3c99c9bee1ccba4d9c8d93088f61094b',
      encodePlayKey: '5b7309680b6db8a307e62cb99b055d4130e71a278cbdf092c830542cad3cdb8e',
      clinit: 'b4511e08ff36b2c803be31a2dd8021f2a049fbabc587e805919e15b45ca7c284',
      headerClass: 'Lcom/github/catvod/spider/merge/ME;',
      headerClinit: '3dc0b269b870de31f4fdfa39e54778e8cc5d9cfb6d83c8903dd80e935ae1227e',
      originMask: 2303,
      playKeyMask: 3066,
      userAgentMask: 1121
    },
    appgz: {
      methods: {
        '<init>': 'e2ba5a4a37b1589bab71e7901d71d012f27e9c31230b39229752158d90907b4a',
        'N': '2cb95ba3ee3db3f7d155ae38bdd39d8b2d4173889c8a1ee090ad9f243d620942',
        'tF': 'b0a670647f413a02a78fc1629ae8bfe0b909da50978e7dc1d843f91f0e7a7210',
        'init': 'e03aceb447f2bf177f591f8faa58665755fa1e93788d04f1bfcee0f8ac56c9c3',
        'playerContent': '627d2eb2e82b2533258475479ed3757463116f4bf1283fe9f26da5bef49ee48a'
      },
      clinit: '73ceb72abb62d4326e733c8d9659e17aef072981e30718f346bf2f657bb83e6e',
      count: 3104,
      origin: [1206, 24, 2160],
      privateKey: [16, 848, 1726],
      publicKey: [864, 216, 1351],
      signatureSuffix: [1508, 36, 604],
      utdidKey: [1857, 44, 3163],
      ua: [1090, 13, 2573],
      version: [1110, 7, 2770],
      pkg: [1128, 44, 1606],
      ver: [1175, 7, 1803],
      code: [1193, 6, 2818]
    }
  },
  'da3f3a7afcfcded4d58d9c3a574dfb5cb2ddcc3db4290b7d8b3a7346f9ee8096': {
    auete: {
      init: 'eb69d4f775b6daf51992de9cba679b08cbcc6cc74f41657cfc96abfd2e7c2e5d',
      player: '234fc41df99212edabdb8daf29729d1fb81b7299e885f1f135e76b2525542978'
    },
    bttwoo: {
      init: '29d4b86958e8938ae42d06b6ebea2f13ec7d7291f73b779f93d56dfa568c7f2d',
      encodePlayKey: '54d96ca7f290c72e10fb937c412947aeae700065e6b39ab848804d0aec68b210',
      clinit: '5e44de6d79539158b740b4bff09e870e337185a00108cb81eaa417fc4fc73c2d',
      headerClass: 'Lcom/github/catvod/spider/merge/py;',
      headerClinit: '4c3d41a2f28119ed234b8c07edbafcb68513e41bd38c2d738ec06accd7ff4fc0',
      originMask: 2525,
      playKeyMask: 814,
      userAgentMask: 1314
    },
    appgz: {
      methods: {
        '<init>': '69949e59be4c3b400c84667662d3ef2dec13ec7408fcad679c7b85c995b4f608',
        'N': 'ab20d133af30ac7d62e08689a2377d8b9f1c22959d1d16b0a307ca2bad8787b3',
        'tF': '3264180889d97e76e7c47568aee1d42fb13161225d89230e6f76305c96867029',
        'init': '470f47c3c9264cfee90a38c9c079b0d795a2f94a3cab46cdfb7524cc7f782cc9',
        'playerContent': '1327ab293c7aecadd64b07161252611eb3dd0b88344a298c00191afb10e04c70'
      },
      clinit: '72fff7eb333499f0008bda15435b3507a40362ed4ce0eea84e6311cc29b5a860',
      count: 3092,
      origin: [1221, 21, 1146],
      privateKey: [16, 848, 2169],
      publicKey: [864, 216, 2699],
      signatureSuffix: [1407, 36, 402],
      utdidKey: [1860, 44, 3174],
      ua: [1105, 13, 1843],
      version: [1125, 7, 2625],
      pkg: [1143, 44, 1861],
      ver: [1190, 7, 1200],
      code: [1208, 6, 2364]
    }
  },
  '6f88b2001d45018aad4e7293566ef739be92dee85c123db4cc062539973fe799': {
    auete: {
      init: '1ca0b0cb8382e382e0fcb3618ed6db3983480e15881dd162e0bc9da4d02e3136',
      player: '6d80cc0b70360c0af6995fd618632b184920b49a73556d7a46e358eb368139a5'
    },
    bttwoo: {
      init: '49ad4592d9aa5f747518891e297c82b357f7cd2ae0124f10b55472ec80f82a47',
      encodePlayKey: '82985609b8a2621de45855ab8430439170be33fb1ddd0f8ece76440c8231353d',
      clinit: '0e6ebb68799c497da9d287d322194ac2ee07fd3c964b64afdd109187274e68c1',
      headerClass: 'Lcom/github/catvod/spider/merge/g8;',
      headerClinit: '0646d6af48b53e6fbb7466b2b53245324f1a15e7e91b3992ef9825d6f0466613',
      headerCount: 1667,
      originMask: 1710,
      playKeyMask: 2905,
      userAgentMask: 1841
    },
    appgz: {
      methods: {
        '<init>': '83f2f88c9f2e8ebd393ab389cb81e13c979e528ab9682935c8a2db210a1aab45',
        'N': '1c8cde14d8d762efade0bbe69d4d4b836571e4bf4380c78331e6d0f0b85e1eb5',
        'tF': 'ebd346bd246c75ed73fd8f03d8ce64ce3b040fbcc947bc90a7d189e80d58f579',
        'init': 'bc71567abd955873c59b6ebbd4e2da7fc0bc731c7516480e5b861ddd8a6c5da3',
        'playerContent': '4d82600507d4042a158843a7362f7ee1916e689b789a37bad17ece35608c192b'
      },
      clinit: 'de7eafb4f831d7df2f8beb56986412461ae553a7914318e59b80d14813100649',
      count: 3085,
      origin: [1266, 21, 2403],
      privateKey: [16, 848, 2451],
      publicKey: [864, 216, 3222],
      signatureSuffix: [1452, 36, 2877],
      utdidKey: [1905, 44, 3129],
      ua: [1150, 13, 2667],
      version: [1170, 7, 2261],
      pkg: [1188, 44, 1577],
      ver: [1235, 7, 353],
      code: [1253, 6, 795]
    }
  }
};

const VALID_DEX_MAGICS = new Set(['dex\n035\0', 'dex\n037\0', 'dex\n038\0', 'dex\n039\0', 'dex\n040\0']);
const artifactCache = new Map();

function rejectInvalid() {
  throw Error('invalid_artifact');
}

function sha256Hex(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}

const CRC32_LUT = (() => {
  const lut = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let acc = i;
    for (let bit = 0; bit < 8; bit++) {
      acc = (acc & 1) ? (0xedb88320 ^ (acc >>> 1)) : (acc >>> 1);
    }
    lut[i] = acc >>> 0;
  }
  return lut;
})();

function crc32(buf) {
  let acc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    acc = CRC32_LUT[(acc ^ buf[i]) & 0xff] ^ (acc >>> 8);
  }
  return (acc ^ 0xffffffff) >>> 0;
}

function adler32(buf) {
  let s1 = 1;
  let s2 = 0;
  for (let i = 0; i < buf.length; i++) {
    s1 = (s1 + buf[i]) % 65521;
    s2 = (s2 + s1) % 65521;
  }
  return ((s2 << 16) | s1) >>> 0;
}

function checkBounds(buf, offset, length) {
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

function zipMember(archive, targetPath, budget = { bytes: 0, entries: 0 }) {
  if (!Buffer.isBuffer(archive) || archive.length > MAX || archive.length < 22) rejectInvalid();
  let eocdPos = -1;
  const minPos = Math.max(0, archive.length - 65557);
  for (let p = archive.length - 22; p >= minPos; p--) {
    if (archive.readUInt32LE(p) === 0x06054b50 && p + 22 + archive.readUInt16LE(p + 20) === archive.length) {
      eocdPos = p;
      break;
    }
  }
  if (eocdPos < 0 || archive.readUInt32LE(eocdPos + 4) !== 0) rejectInvalid();

  const entryCount = archive.readUInt16LE(eocdPos + 10);
  const cdSize = archive.readUInt32LE(eocdPos + 12);
  const cdOffset = archive.readUInt32LE(eocdPos + 16);
  if (
    entryCount !== archive.readUInt16LE(eocdPos + 8) ||
    entryCount < 1 ||
    entryCount > 2048 ||
    cdOffset + cdSize !== eocdPos
  ) {
    rejectInvalid();
  }
  if ((budget.entries += entryCount) > 2048) rejectInvalid();

  let cursor = cdOffset;
  let targetEntry = null;
  const seenNames = new Set();
  const spans = [];

  for (let i = 0; i < entryCount; i++) {
    checkBounds(archive, cursor, 46);
    if (archive.readUInt32LE(cursor) !== 0x02014b50) rejectInvalid();
    const gpFlags = archive.readUInt16LE(cursor + 8);
    const compMethod = archive.readUInt16LE(cursor + 10);
    const expectedCrc = archive.readUInt32LE(cursor + 16);
    const compSize = archive.readUInt32LE(cursor + 20);
    const uncompSize = archive.readUInt32LE(cursor + 24);
    const nameLen = archive.readUInt16LE(cursor + 28);
    const extraLen = archive.readUInt16LE(cursor + 30);
    const commentLen = archive.readUInt16LE(cursor + 32);
    const localOff = archive.readUInt32LE(cursor + 42);
    checkBounds(archive, cursor + 46, nameLen + extraLen + commentLen);

    if (
      (gpFlags & ~0x080e) !== 0 ||
      (compMethod !== 0 && compMethod !== 8) ||
      archive.readUInt16LE(cursor + 34) !== 0 ||
      uncompSize > MAX ||
      compSize > MAX
    ) {
      rejectInvalid();
    }
    if ((budget.bytes += uncompSize) > 64 * 1024 * 1024) rejectInvalid();

    const rawName = archive.subarray(cursor + 46, cursor + 46 + nameLen);
    const entryName = rawName.toString('utf8');
    if (
      !entryName ||
      !Buffer.from(entryName).equals(rawName) ||
      entryName.includes('\\') ||
      entryName.includes('\0') ||
      entryName.startsWith('/') ||
      entryName.split('/').some(seg => seg === '..' || seg === '.')
    ) {
      rejectInvalid();
    }
    if (seenNames.has(entryName)) rejectInvalid();
    seenNames.add(entryName);

    checkBounds(archive, localOff, 30);
    if (
      localOff >= cdOffset ||
      archive.readUInt32LE(localOff) !== 0x04034b50 ||
      (archive.readUInt16LE(localOff + 6) & ~0x0006) !== (gpFlags & ~0x0006) ||
      archive.readUInt16LE(localOff + 8) !== compMethod
    ) {
      rejectInvalid();
    }
    const locNameLen = archive.readUInt16LE(localOff + 26);
    const locExtraLen = archive.readUInt16LE(localOff + 28);
    const dataStart = localOff + 30 + locNameLen + locExtraLen;
    checkBounds(archive, localOff + 30, locNameLen + locExtraLen);
    if (!archive.subarray(localOff + 30, localOff + 30 + locNameLen).equals(rawName) || dataStart + compSize > cdOffset) {
      rejectInvalid();
    }
    if (
      !(gpFlags & 8) &&
      (archive.readUInt32LE(localOff + 14) !== expectedCrc ||
        archive.readUInt32LE(localOff + 18) !== compSize ||
        archive.readUInt32LE(localOff + 22) !== uncompSize)
    ) {
      rejectInvalid();
    }

    let spanEnd = dataStart + compSize;
    if (gpFlags & 8) {
      checkBounds(archive, spanEnd, 12);
      if (archive.readUInt32LE(spanEnd) === 0x08074b50) spanEnd += 4;
      checkBounds(archive, spanEnd, 12);
      if (
        archive.readUInt32LE(spanEnd) !== expectedCrc ||
        archive.readUInt32LE(spanEnd + 4) !== compSize ||
        archive.readUInt32LE(spanEnd + 8) !== uncompSize
      ) {
        rejectInvalid();
      }
      spanEnd += 12;
    }
    if (spanEnd > cdOffset) rejectInvalid();
    spans.push([localOff, spanEnd]);
    if (entryName === targetPath) {
      targetEntry = { data: dataStart, packed: compSize, size: uncompSize, method: compMethod, crc: expectedCrc };
    }
    cursor += 46 + nameLen + extraLen + commentLen;
  }

  if (cursor !== eocdPos || !targetEntry) rejectInvalid();
  spans.sort((a, b) => a[0] - b[0]);
  for (let i = 1; i < spans.length; i++) {
    if (spans[i][0] < spans[i - 1][1]) rejectInvalid();
  }

  const slice = archive.subarray(targetEntry.data, targetEntry.data + targetEntry.packed);
  let out;
  try {
    out = targetEntry.method === 0
      ? Buffer.from(slice)
      : zlib.inflateRawSync(slice, { maxOutputLength: Math.max(1, targetEntry.size) });
  } catch (_) {
    rejectInvalid();
  }
  if (out.length !== targetEntry.size || crc32(out) !== targetEntry.crc) rejectInvalid();
  return out;
}

function unwrapGuard(bytes) {
  const out = Buffer.from(bytes);
  for (let i = 0; i < out.length; i++) {
    const b = out[i];
    if (b === 1 || b === 2 || b === 5 || b === 6) out[i] = b ^ 7;
  }
  return out;
}

function readFtyGuardArtifact(archiveBytes, needDex = true) {
  const digest = Buffer.isBuffer(archiveBytes) && archiveBytes.length <= MAX ? sha256Hex(archiveBytes) : '';
  if (digest && needDex) {
    const cached = artifactCache.get(digest);
    if (cached && cached.reader) return cached;
  }
  const budget = { bytes: 0, entries: 0 };
  let nativeLib;
  try {
    nativeLib = zipMember(archiveBytes, 'assets/ftyguard_v8.so', budget);
  } catch (_) {
    throw Error('guard_artifact_unsupported');
  }
  const nativeSha = sha256Hex(nativeLib);
  if (nativeLib.length !== 102440 || !Object.hasOwn(FTY_NATIVE_MASKS, nativeSha)) {
    throw Error('guard_artifact_unsupported');
  }
  const base = { native: nativeLib, nativeSha, mask: FTY_NATIVE_MASKS[nativeSha] };
  if (!needDex) return base;

  const wrapped = zipMember(archiveBytes, 'assets/ftyshinidie.guard', budget);
  const dexBytes = zipMember(unwrapGuard(wrapped), 'classes.dex', budget);
  const full = { ...base, reader: new Dex(dexBytes) };
  if (digest) {
    if (artifactCache.size >= 2) artifactCache.delete(artifactCache.keys().next().value);
    artifactCache.set(digest, full);
  }
  return full;
}

class Dex {
  constructor(bytes) {
    this.bytes = bytes;
    checkBounds(bytes, 0, 112);
    const magic = bytes.subarray(0, 8).toString('latin1');
    if (
      bytes.length > MAX ||
      !VALID_DEX_MAGICS.has(magic) ||
      this.u32(32) !== bytes.length ||
      this.u32(36) !== 112 ||
      this.u32(40) !== 0x12345678
    ) {
      rejectInvalid();
    }
    const sha1 = crypto.createHash('sha1').update(bytes.subarray(32)).digest();
    if (!sha1.equals(bytes.subarray(12, 32)) || adler32(bytes.subarray(12)) !== this.u32(8)) {
      rejectInvalid();
    }
    this.strings = this.table(56, 4).map(off => this.string(this.u32(off)));
    this.types = this.table(64, 4).map(off => this.at(this.strings, this.u32(off)));
    this.protos = this.table(72, 12).map(off => [this.at(this.types, this.u32(off + 4)), this.u32(off + 8)]);
    this.fields = this.table(80, 8).map(off => [
      this.at(this.types, this.u16(off)),
      this.at(this.types, this.u16(off + 2)),
      this.at(this.strings, this.u32(off + 4))
    ]);
    this.methods = this.table(88, 8).map(off => [
      this.at(this.types, this.u16(off)),
      this.at(this.protos, this.u16(off + 2)),
      this.at(this.strings, this.u32(off + 4))
    ]);
  }

  classNames() {
    if (!this._classNames) {
      this._classNames = this.table(96, 32).map(off => this.at(this.types, this.u32(off)));
    }
    return this._classNames;
  }

  at(arr, idx) {
    if (!Number.isInteger(idx) || idx < 0 || idx >= arr.length) rejectInvalid();
    return arr[idx];
  }

  u16(off) {
    checkBounds(this.bytes, off, 2);
    return this.bytes.readUInt16LE(off);
  }

  u32(off) {
    checkBounds(this.bytes, off, 4);
    return this.bytes.readUInt32LE(off);
  }

  uleb(off) {
    let val = 0;
    for (let i = 0; i < 5; i++) {
      checkBounds(this.bytes, off + i, 1);
      const b = this.bytes[off + i];
      if (i === 4 && b > 15) rejectInvalid();
      val += (b & 0x7f) * 2 ** (i * 7);
      if ((b & 0x80) === 0) return [val, off + i + 1];
    }
    rejectInvalid();
  }

  table(headerOff, stride) {
    const count = this.u32(headerOff);
    const base = this.u32(headerOff + 4);
    if (count > 262144) rejectInvalid();
    checkBounds(this.bytes, base, count * stride);
    return Array.from({ length: count }, (_, i) => base + i * stride);
  }

  string(off) {
    let len;
    let p = off;
    [len, p] = this.uleb(p);
    if (len > 1024 * 1024) rejectInvalid();
    const units = [];
    while (units.length < len) {
      checkBounds(this.bytes, p, 1);
      const b0 = this.bytes[p++];
      if (b0 >= 1 && b0 < 0x80) {
        units.push(b0);
      } else if ((b0 & 0xe0) === 0xc0) {
        checkBounds(this.bytes, p, 1);
        const b1 = this.bytes[p++];
        const cu = ((b0 & 0x1f) << 6) | (b1 & 0x3f);
        if ((b1 & 0xc0) !== 0x80 || (cu < 0x80 && cu !== 0)) rejectInvalid();
        units.push(cu);
      } else if ((b0 & 0xf0) === 0xe0) {
        checkBounds(this.bytes, p, 2);
        const b1 = this.bytes[p++];
        const b2 = this.bytes[p++];
        const cu = ((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f);
        if ((b1 & 0xc0) !== 0x80 || (b2 & 0xc0) !== 0x80 || cu < 0x800) rejectInvalid();
        units.push(cu);
      } else {
        rejectInvalid();
      }
    }
    checkBounds(this.bytes, p, 1);
    if (this.bytes[p] !== 0) rejectInvalid();
    const parts = [];
    for (let i = 0; i < units.length; i += 4096) {
      parts.push(String.fromCharCode(...units.slice(i, i + 4096)));
    }
    return parts.join('');
  }

  reviewedCode(className, methodName, expectedHash) {
    const matches = this.table(96, 32).filter(off => this.at(this.types, this.u32(off)) === className);
    if (matches.length !== 1) rejectInvalid();
    let p = this.u32(matches[0] + 24);
    if (!p) rejectInvalid();
    const counts = [];
    for (let i = 0; i < 4; i++) {
      let n;
      [n, p] = this.uleb(p);
      if (n > 65536) rejectInvalid();
      counts.push(n);
    }
    for (let i = 0; i < counts[0] + counts[1]; i++) {
      [, p] = this.uleb(p);
      [, p] = this.uleb(p);
    }
    let chosen = null;
    for (const count of counts.slice(2)) {
      let idx = 0;
      for (let i = 0; i < count; i++) {
        let delta;
        let codeOff;
        [delta, p] = this.uleb(p);
        [, p] = this.uleb(p);
        [codeOff, p] = this.uleb(p);
        idx += delta;
        const [owner, , name] = this.at(this.methods, idx);
        if (owner === className && name === methodName) {
          if (chosen !== null || !codeOff) rejectInvalid();
          chosen = codeOff;
        }
      }
    }
    if (chosen === null) rejectInvalid();
    const size = this.u32(chosen + 12);
    if (!size || size > 65536) rejectInvalid();
    checkBounds(this.bytes, chosen, 16 + size * 2);
    if (sha256Hex(this.bytes.subarray(chosen, chosen + 16 + size * 2)) !== expectedHash) rejectInvalid();
    return { offset: chosen, size };
  }

  reviewedCodeByHash(className, methodName, expectedHash) {
    const matches = this.table(96, 32).filter(off => this.at(this.types, this.u32(off)) === className);
    if (matches.length !== 1) rejectInvalid();
    let p = this.u32(matches[0] + 24);
    if (!p) rejectInvalid();
    const counts = [];
    for (let i = 0; i < 4; i++) {
      let n;
      [n, p] = this.uleb(p);
      if (n > 65536) rejectInvalid();
      counts.push(n);
    }
    for (let i = 0; i < counts[0] + counts[1]; i++) {
      [, p] = this.uleb(p);
      [, p] = this.uleb(p);
    }
    let chosen = null;
    for (const count of counts.slice(2)) {
      let idx = 0;
      for (let i = 0; i < count; i++) {
        let delta;
        let codeOff;
        [delta, p] = this.uleb(p);
        [, p] = this.uleb(p);
        [codeOff, p] = this.uleb(p);
        idx += delta;
        const [owner, , name] = this.at(this.methods, idx);
        if (owner === className && name === methodName && codeOff) {
          const size = this.u32(codeOff + 12);
          if (!size || size > 65536) rejectInvalid();
          checkBounds(this.bytes, codeOff, 16 + size * 2);
          if (sha256Hex(this.bytes.subarray(codeOff, codeOff + 16 + size * 2)) === expectedHash) {
            if (chosen !== null) rejectInvalid();
            chosen = { offset: codeOff, size };
          }
        }
      }
    }
    if (chosen === null) rejectInvalid();
    return chosen;
  }

  reviewedLiteralByHash(className, methodName, expectedHash, unit) {
    const { offset, size } = this.reviewedCodeByHash(className, methodName, expectedHash);
    if (!Number.isInteger(unit) || unit < 0 || unit + 1 >= size) rejectInvalid();
    const ins = offset + 16 + unit * 2;
    const op = this.u16(ins) & 0xff;
    if (op === 0x1a) return this.at(this.strings, this.u16(ins + 2));
    if (op === 0x1b) {
      if (unit + 2 >= size) rejectInvalid();
      return this.at(this.strings, this.u32(ins + 2));
    }
    rejectInvalid();
  }

  reviewedShortArray(className, expectedHash, fieldName, payloadUnit, count) {
    const { offset, size } = this.reviewedCode(className, '<clinit>', expectedHash);
    if (
      !Number.isInteger(payloadUnit) ||
      payloadUnit < 10 ||
      !Number.isInteger(count) ||
      count < 1 ||
      count > 4096 ||
      payloadUnit + 4 + count > size ||
      this.u16(offset + 2) !== 0
    ) {
      rejectInvalid();
    }
    const base = offset + 16;
    if (
      this.u16(base) !== 0x0013 ||
      this.u16(base + 2) !== count ||
      this.u16(base + 4) !== 0x0023 ||
      this.at(this.types, this.u16(base + 6)) !== '[S' ||
      this.u16(base + 8) !== 0x0026 ||
      4 + this.u32(base + 10) !== payloadUnit ||
      this.u16(base + 14) !== 0x0069
    ) {
      rejectInvalid();
    }
    const fld = this.at(this.fields, this.u16(base + 16));
    if (fld[0] !== className || fld[1] !== '[S' || fld[2] !== fieldName) rejectInvalid();
    const payload = base + payloadUnit * 2;
    if (this.u16(payload) !== 0x0300 || this.u16(payload + 2) !== 2 || this.u32(payload + 4) !== count) {
      rejectInvalid();
    }
    return Array.from({ length: count }, (_, i) => this.u16(payload + 8 + i * 2));
  }

  reviewedLiteral(className, methodName, expectedHash, unit, fieldName) {
    const { offset, size } = this.reviewedCode(className, methodName, expectedHash);
    if (!Number.isInteger(unit) || unit < 0 || unit + 1 >= size) rejectInvalid();
    const ins = offset + 16 + unit * 2;
    const w0 = this.u16(ins);
    if ((w0 & 0xff) !== 0x1a) rejectInvalid();
    if (fieldName) {
      if (unit + 3 >= size) rejectInvalid();
      const putOp = this.u16(ins + 4);
      const fld = this.at(this.fields, this.u16(ins + 6));
      if (
        (putOp & 0xff) !== 0x5b ||
        ((putOp >>> 8) & 0x0f) !== (w0 >>> 8) ||
        (putOp >>> 12) !== (this.u16(offset) - this.u16(offset + 2)) ||
        fld[0] !== className ||
        fld[1] !== 'Ljava/lang/String;' ||
        fld[2] !== fieldName
      ) {
        rejectInvalid();
      }
    }
    return this.at(this.strings, this.u16(ins + 2));
  }

  literalFields(className) {
    const matches = this.table(96, 32).filter(off => this.at(this.types, this.u32(off)) === className);
    if (matches.length !== 1) rejectInvalid();
    let p = this.u32(matches[0] + 24);
    if (!p) rejectInvalid();
    const counts = [];
    for (let i = 0; i < 4; i++) {
      let n;
      [n, p] = this.uleb(p);
      if (n > 65536) rejectInvalid();
      counts.push(n);
    }
    for (let i = 0; i < counts[0] + counts[1]; i++) {
      [, p] = this.uleb(p);
      [, p] = this.uleb(p);
    }
    let methodIdx = 0;
    let initCode = null;
    for (let i = 0; i < counts[2]; i++) {
      let delta;
      let codeOff;
      [delta, p] = this.uleb(p);
      [, p] = this.uleb(p);
      [codeOff, p] = this.uleb(p);
      methodIdx += delta;
      const [owner, proto, name] = this.at(this.methods, methodIdx);
      if (owner === className && name === '<init>' && proto[0] === 'V' && proto[1] === 0) {
        if (initCode !== null) rejectInvalid();
        initCode = codeOff;
      }
    }
    if (!initCode) rejectInvalid();
    const regCount = this.u16(initCode);
    const inCount = this.u16(initCode + 2);
    const size = this.u32(initCode + 12);
    if (inCount !== 1 || this.u16(initCode + 6) !== 0 || !size || size > 256) rejectInvalid();
    checkBounds(this.bytes, initCode + 16, size * 2);
    const words = Array.from({ length: size }, (_, i) => this.u16(initCode + 16 + i * 2));
    if (words[size - 1] !== 0x000e) rejectInvalid();

    const regs = new Map();
    const fields = Object.create(null);
    let idx = 0;
    while (idx < size) {
      const w = words[idx];
      const op = w & 0xff;
      if (op === 0x70 && idx === 0 && idx + 2 < size) {
        const [owner, proto, name] = this.at(this.methods, words[idx + 1]);
        if (
          !['Ljava/lang/Object;', 'Lcom/github/catvod/crawler/Spider;'].includes(owner) ||
          name !== '<init>' ||
          proto[0] !== 'V' ||
          proto[1] !== 0 ||
          (w >>> 12) !== 1 ||
          (words[idx + 2] & 0x0f) !== regCount - 1
        ) {
          rejectInvalid();
        }
        idx += 3;
      } else if ((op === 0x1a || op === 0x1b) && idx + (op === 0x1b ? 2 : 1) < size) {
        const strIdx = words[idx + 1] + (op === 0x1b ? words[idx + 2] * 65536 : 0);
        const dstReg = w >>> 8;
        if (dstReg >= regCount) rejectInvalid();
        regs.set(dstReg, this.at(this.strings, strIdx));
        idx += op === 0x1b ? 3 : 2;
      } else if (op === 0x5b && idx + 1 < size) {
        const srcReg = (w >>> 8) & 0x0f;
        const objReg = w >>> 12;
        const [owner, type, name] = this.at(this.fields, words[idx + 1]);
        if (
          owner !== className ||
          type !== 'Ljava/lang/String;' ||
          objReg !== regCount - 1 ||
          !regs.has(srcReg) ||
          Object.hasOwn(fields, name)
        ) {
          rejectInvalid();
        }
        fields[name] = regs.get(srcReg);
        idx += 2;
      } else if (w === 0x000e && idx === size - 1) {
        idx += 1;
      } else {
        rejectInvalid();
      }
    }
    return fields;
  }

  protoSig(proto) {
    const [retType, paramOff] = proto;
    if (!paramOff) return retType + '()';
    const count = this.u32(paramOff);
    if (count > 256) rejectInvalid();
    checkBounds(this.bytes, paramOff + 4, count * 2);
    const params = [];
    for (let i = 0; i < count; i++) {
      params.push(this.at(this.types, this.u16(paramOff + 4 + i * 2)));
    }
    return retType + '(' + params.join(',') + ')';
  }

  insnWidth(codeOff, unit, size) {
    if (!Number.isInteger(unit) || unit < 0 || unit >= size) rejectInvalid();
    const ins = codeOff + 16 + unit * 2;
    const w0 = this.u16(ins);
    let width;
    if (w0 === 0x0100) {
      if (unit + 4 > size) rejectInvalid();
      width = 4 + this.u16(ins + 2) * 2;
    } else if (w0 === 0x0200) {
      if (unit + 2 > size) rejectInvalid();
      width = 2 + this.u16(ins + 2) * 4;
    } else if (w0 === 0x0300) {
      if (unit + 4 > size) rejectInvalid();
      const elemW = this.u16(ins + 2);
      const elemCount = this.u32(ins + 4);
      if (elemW > 16 || elemCount > 65536) rejectInvalid();
      width = 4 + Math.ceil((elemW * elemCount) / 2);
    } else {
      const op = w0 & 0xff;
      if (op === 0x18) width = 5;
      else if (
        op === 0x03 || op === 0x06 || op === 0x09 || op === 0x14 || op === 0x17 || op === 0x1b ||
        (op >= 0x24 && op <= 0x26) || (op >= 0x2a && op <= 0x2c) ||
        (op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
      ) {
        width = 3;
      } else if (
        op === 0x02 || op === 0x05 || op === 0x08 || op === 0x13 || op === 0x15 || op === 0x16 ||
        op === 0x19 || op === 0x1a || op === 0x1c || op === 0x1f || op === 0x20 || op === 0x22 ||
        op === 0x23 || op === 0x29 || (op >= 0x2d && op <= 0x3d) || (op >= 0x44 && op <= 0x6d) ||
        (op >= 0x90 && op <= 0xaf) || (op >= 0xd0 && op <= 0xe2)
      ) {
        width = 2;
      } else {
        width = 1;
      }
    }
    if (!Number.isSafeInteger(width) || width < 1 || unit + width > size) rejectInvalid();
    return width;
  }

  classMethods(className) {
    const matches = this.table(96, 32).filter(off => this.at(this.types, this.u32(off)) === className);
    if (!matches.length) return null;
    if (matches.length !== 1) rejectInvalid();
    let p = this.u32(matches[0] + 24);
    if (!p) return [];
    const counts = [];
    for (let i = 0; i < 4; i++) {
      let n;
      [n, p] = this.uleb(p);
      if (n > 65536) rejectInvalid();
      counts.push(n);
    }
    for (let i = 0; i < counts[0] + counts[1]; i++) {
      [, p] = this.uleb(p);
      [, p] = this.uleb(p);
    }
    const list = [];
    for (const count of counts.slice(2)) {
      let idx = 0;
      for (let i = 0; i < count; i++) {
        let delta;
        let codeOff;
        [delta, p] = this.uleb(p);
        [, p] = this.uleb(p);
        [codeOff, p] = this.uleb(p);
        idx += delta;
        const [owner, proto, name] = this.at(this.methods, idx);
        if (owner === className && codeOff) {
          const size = this.u32(codeOff + 12);
          if (!size || size > 65536) rejectInvalid();
          checkBounds(this.bytes, codeOff, 16 + size * 2);
          list.push({ name, proto, sig: this.protoSig(proto), offset: codeOff, size });
        }
      }
    }
    return list;
  }

  extractXorConstants(className) {
    const methods = this.classMethods(className);
    if (!methods) return null;
    const clinit = methods.find(m => m.name === '<clinit>' && m.sig === 'V()');
    if (!clinit || clinit.size < 14 || this.u16(clinit.offset + 2) !== 0) return null;

    const base = clinit.offset + 16;
    if (
      this.u16(base) !== 0x0013 ||
      this.u16(base + 4) !== 0x0023 ||
      this.at(this.types, this.u16(base + 6)) !== '[S' ||
      this.u16(base + 8) !== 0x0026 ||
      this.u16(base + 14) !== 0x0069
    ) {
      return null;
    }
    const count = this.u16(base + 2);
    const payloadUnit = 4 + this.u32(base + 10);
    const fld = this.at(this.fields, this.u16(base + 16));
    if (!count || count > 8192 || payloadUnit < 10 || payloadUnit + 4 + count > clinit.size) return null;
    if (fld[0] !== className || fld[1] !== '[S') return null;

    const payload = base + payloadUnit * 2;
    if (this.u16(payload) !== 0x0300 || this.u16(payload + 2) !== 2 || this.u32(payload + 4) !== count) return null;
    const values = Array.from({ length: count }, (_, i) => this.u16(payload + 8 + i * 2));

    const maskBySlice = new Map();
    const calls = [];
    const byMethod = new Map();

    for (const m of methods) {
      let savedRegs = null;
      let regs = new Map();
      const mCalls = [];
      for (let u = 0; u < m.size; ) {
        const w = this.insnWidth(m.offset, u, m.size);
        const ins = m.offset + 16 + u * 2;
        const w0 = this.u16(ins);
        const op = w0 & 0xff;
        if (w0 !== 0x0100 && w0 !== 0x0200 && w0 !== 0x0300) {
          if (op === 0x12) {
            let imm = (w0 >>> 12) & 0x0f;
            if (imm >= 8) imm -= 16;
            regs.set((w0 >>> 8) & 0x0f, imm);
          } else if (op === 0x13) {
            const raw = this.u16(ins + 2);
            regs.set(w0 >>> 8, raw >= 0x8000 ? raw - 0x10000 : raw);
          } else if (op === 0x14) {
            regs.set(w0 >>> 8, this.u32(ins + 2) | 0);
          } else if (op === 0x15) {
            regs.set(w0 >>> 8, (this.u16(ins + 2) << 16) | 0);
          } else if (op === 0x01) {
            const dst = (w0 >>> 8) & 0x0f;
            const src = (w0 >>> 12) & 0x0f;
            if (regs.has(src)) regs.set(dst, regs.get(src));
            else regs.delete(dst);
          } else if (op === 0x02) {
            const dst = w0 >>> 8;
            const src = this.u16(ins + 2);
            if (regs.has(src)) regs.set(dst, regs.get(src));
            else regs.delete(dst);
          } else if (op === 0x03) {
            const dst = this.u16(ins + 2);
            const src = this.u16(ins + 4);
            if (regs.has(src)) regs.set(dst, regs.get(src));
            else regs.delete(dst);
          } else if (op === 0x0a || op === 0x0c || op === 0x1a || op === 0x1b || op === 0x22) {
            regs.delete(w0 >>> 8);
          } else if (op === 0x2b || op === 0x2c) {
            if (!savedRegs) savedRegs = new Map(regs);
          } else if (op === 0x28 || op === 0x29 || op === 0x2a || (op >= 0x0e && op <= 0x11) || op === 0x27) {
            if (savedRegs) regs = new Map(savedRegs);
          } else if ((op === 0x71 || op === 0x77) && u + 2 < m.size) {
            const [, proto] = this.at(this.methods, this.u16(ins + 2));
            if (this.protoSig(proto) === 'Ljava/lang/String;([S,I,I,I)') {
              let rStart;
              let rLen;
              let rMask;
              if (op === 0x71 && ((w0 >>> 12) & 0x0f) === 4) {
                const w2 = this.u16(ins + 4);
                rStart = (w2 >>> 4) & 0x0f;
                rLen = (w2 >>> 8) & 0x0f;
                rMask = (w2 >>> 12) & 0x0f;
              } else if (op === 0x77 && (w0 >>> 8) === 4) {
                const firstReg = this.u16(ins + 4);
                rStart = firstReg + 1;
                rLen = firstReg + 2;
                rMask = firstReg + 3;
              }
              if (rStart !== undefined && regs.has(rStart) && regs.has(rLen) && regs.has(rMask)) {
                const st = regs.get(rStart);
                const ln = regs.get(rLen);
                const mk = regs.get(rMask) & 0xffff;
                if (st >= 0 && ln >= 0 && st + ln <= values.length) {
                  maskBySlice.set(st + ':' + ln, mk);
                  const segs = [];
                  for (let i = 0; i < ln; i += 4096) {
                    const chunk = [];
                    const end = Math.min(ln, i + 4096);
                    for (let j = i; j < end; j++) chunk.push(values[st + j] ^ mk);
                    segs.push(String.fromCharCode(...chunk));
                  }
                  const entry = { method: m.name, sig: m.sig, start: st, len: ln, mask: mk, value: segs.join('') };
                  calls.push(entry);
                  mCalls.push(entry);
                }
              }
            }
          }
        }
        u += w;
      }
      if (mCalls.length) {
        if (!byMethod.has(m.name)) byMethod.set(m.name, []);
        byMethod.get(m.name).push(...mCalls);
      }
    }
    return { count, payloadUnit, values, maskBySlice, calls, byMethod };
  }

  _scanMethodLiterals(m) {
    const list = [];
    const atUnit = new Map();
    for (let u = 0; u < m.size; ) {
      const w = this.insnWidth(m.offset, u, m.size);
      const ins = m.offset + 16 + u * 2;
      const w0 = this.u16(ins);
      const op = w0 & 0xff;
      if (w0 !== 0x0100 && w0 !== 0x0200 && w0 !== 0x0300) {
        if (op === 0x1a && u + 1 < m.size) {
          const val = this.at(this.strings, this.u16(ins + 2));
          list.push({ unit: u, value: val });
          atUnit.set(u, val);
        } else if (op === 0x1b && u + 2 < m.size) {
          const val = this.at(this.strings, this.u32(ins + 2));
          list.push({ unit: u, value: val });
          atUnit.set(u, val);
        }
      }
      u += w;
    }
    return { name: m.name, sig: m.sig, size: m.size, list, atUnit };
  }

  extractAllClassLiterals(className) {
    const methods = this.classMethods(className);
    if (!methods) return null;
    return methods.map(m => this._scanMethodLiterals(m));
  }

  extractMethodLiterals(className, methodName) {
    const methods = this.classMethods(className);
    if (!methods) return null;
    return methods.filter(m => m.name === methodName).map(m => this._scanMethodLiterals(m));
  }
}

function parseEndpoint(raw) {
  if (typeof raw !== 'string' || raw.length > 2048) rejectInvalid();
  let u;
  try {
    u = new URL(raw);
  } catch (_) {
    rejectInvalid();
  }
  if (
    (u.protocol !== 'http:' && u.protocol !== 'https:') ||
    !u.hostname ||
    u.username ||
    u.password ||
    u.hash
  ) {
    rejectInvalid();
  }
  return u;
}

function decodeXorSlice(arr, start, length, mask) {
  const chars = new Array(length);
  for (let i = 0; i < length; i++) {
    chars[i] = String.fromCharCode(arr[start + i] ^ mask);
  }
  return chars.join('');
}

function extractKnownPlugin(archiveBytes, adapter = 'dm84-v1') {
  if (!Buffer.isBuffer(archiveBytes) || archiveBytes.length > MAX) rejectInvalid();
  const digest = sha256Hex(archiveBytes);
  const profile = KNOWN_PROFILES[digest];

  let reader;
  if (profile) {
    const cached = artifactCache.get(digest);
    if (cached && cached.reader) {
      reader = cached.reader;
    } else {
      const budget = { bytes: 0, entries: 0 };
      const wrapped = zipMember(archiveBytes, 'assets/ftyshinidie.guard', budget);
      const dexBytes = zipMember(unwrapGuard(wrapped), 'classes.dex', budget);
      reader = new Dex(dexBytes);
      if (artifactCache.size >= 2) artifactCache.delete(artifactCache.keys().next().value);
      artifactCache.set(digest, { reader });
    }
  } else {
    ({ reader } = readFtyGuardArtifact(archiveBytes, true));
  }

  if (adapter === 'auete-v1') {
    const cls = 'Lcom/github/catvod/spider/Auete;';
    let originUrl;
    let mediaUrl;
    if (profile) {
      originUrl = parseEndpoint(reader.reviewedLiteral(cls, '<init>', profile.auete.init, 3, 'yq'));
      mediaUrl = parseEndpoint(reader.reviewedLiteral(cls, 'playerContent', profile.auete.player, 299));
    } else {
      if (!reader.classMethods(cls)) throw Error('guard_artifact_unsupported');
      const initLits = reader.extractMethodLiterals(cls, '<init>');
      const playLits = reader.extractMethodLiterals(cls, 'playerContent');
      if (!initLits || initLits.length !== 1 || !playLits || playLits.length !== 1) rejectInvalid();
      let rawOrigin = initLits[0].atUnit.get(3);
      if (typeof rawOrigin !== 'string' || !/^https?:\/\//i.test(rawOrigin)) {
        const hits = initLits[0].list.filter(x => /^https?:\/\/[^/?#]+\/?$/i.test(x.value));
        if (hits.length !== 1) rejectInvalid();
        rawOrigin = hits[0].value;
      }
      let rawMedia = playLits[0].atUnit.get(299);
      if (typeof rawMedia !== 'string' || !/^https?:\/\//i.test(rawMedia)) {
        const hits = playLits[0].list.filter(x => /^https?:\/\/[^?#]+\/$/i.test(x.value));
        if (hits.length !== 1) rejectInvalid();
        rawMedia = hits[0].value;
      }
      originUrl = parseEndpoint(rawOrigin);
      mediaUrl = parseEndpoint(rawMedia);
    }
    if (originUrl.pathname !== '/' || originUrl.search || mediaUrl.search || !mediaUrl.pathname.endsWith('/')) {
      rejectInvalid();
    }
    return {
      origin: originUrl.origin,
      mediaBase: mediaUrl.href,
      userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/118.0.0.0 Safari/537.36'
    };
  }

  if (adapter === 'appgz-v1') {
    const cls = 'Lcom/github/catvod/spider/Appgz;';
    let readSlice;
    let tpl;
    if (profile) {
      const spec = profile.appgz;
      for (const [mName, mHash] of Object.entries(spec.methods)) {
        reader.reviewedCode(cls, mName, mHash);
      }
      const values = reader.reviewedShortArray(cls, spec.clinit, 'short', 38, spec.count);
      readSlice = ([st, ln, mk]) => decodeXorSlice(values, st, ln, mk);
      tpl = spec;
    } else {
      const xorInfo = reader.extractXorConstants(cls);
      if (!xorInfo) throw Error('guard_artifact_unsupported');
      const requiredKeys = ['origin', 'privateKey', 'publicKey', 'signatureSuffix', 'utdidKey', 'ua', 'version', 'pkg', 'ver', 'code'];
      const templates = [
        KNOWN_PROFILES['6f88b2001d45018aad4e7293566ef739be92dee85c123db4cc062539973fe799'].appgz,
        KNOWN_PROFILES['da3f3a7afcfcded4d58d9c3a574dfb5cb2ddcc3db4290b7d8b3a7346f9ee8096'].appgz,
        KNOWN_PROFILES['88e67402129e7db92669fb351397ecd4d09709e6c70b577f22a19cfb0ad5f204'].appgz
      ];
      tpl = templates.find(c => c.count === xorInfo.count && requiredKeys.every(k => xorInfo.maskBySlice.has(c[k][0] + ':' + c[k][1])))
        || templates.find(c => requiredKeys.every(k => xorInfo.maskBySlice.has(c[k][0] + ':' + c[k][1])));
      if (!tpl) rejectInvalid();
      readSlice = ([st, ln]) => {
        const mk = xorInfo.maskBySlice.get(st + ':' + ln);
        if (mk === undefined) rejectInvalid();
        return decodeXorSlice(xorInfo.values, st, ln, mk);
      };
    }
    const originUrl = parseEndpoint(readSlice(tpl.origin));
    if (originUrl.pathname !== '/' || originUrl.search) rejectInvalid();
    const ver = readSlice(tpl.ver);
    const out = {
      origin: originUrl.origin,
      privateKey: readSlice(tpl.privateKey),
      publicKey: readSlice(tpl.publicKey),
      signatureSuffix: readSlice(tpl.signatureSuffix),
      utdidKey: readSlice(tpl.utdidKey),
      headers: {
        'User-Agent': readSlice(tpl.ua),
        'Version': readSlice(tpl.version),
        'PackageName': readSlice(tpl.pkg),
        'Ver': ver,
        'api-ver': ver,
        'code': readSlice(tpl.code)
      }
    };
    if (
      ![out.privateKey, out.publicKey].every(v => /^[A-Za-z0-9+/]+={0,2}$/.test(v)) ||
      Object.values(out.headers).some(v => !v || /[\r\n\0]/.test(v))
    ) {
      rejectInvalid();
    }
    return out;
  }

  if (adapter === 'bttwoo-v1') {
    const cls = 'Lcom/github/catvod/spider/Bttwoo;';
    let rawOrigin;
    let playKey;
    let userAgent;
    if (profile) {
      const b = profile.bttwoo;
      reader.reviewedCode(cls, '<init>', b.init);
      reader.reviewedCode(cls, 'encodePlayKey', b.encodePlayKey);
      const values = reader.reviewedShortArray(cls, b.clinit, 'short', 10, 686);
      const headerValues = reader.reviewedShortArray(b.headerClass, b.headerClinit, 'short', 316, b.headerCount ?? 1667);
      rawOrigin = decodeXorSlice(values, 0, 23, b.originMask);
      playKey = decodeXorSlice(values, 24, 20, b.playKeyMask);
      userAgent = decodeXorSlice(headerValues, 1048, 117, b.userAgentMask);
    } else {
      const xorInfo = reader.extractXorConstants(cls);
      if (!xorInfo) throw Error('guard_artifact_unsupported');
      const originMask = xorInfo.maskBySlice.get('0:23');
      const playKeyMask = xorInfo.maskBySlice.get('24:20');
      if (originMask === undefined || playKeyMask === undefined) rejectInvalid();
      rawOrigin = decodeXorSlice(xorInfo.values, 0, 23, originMask);
      playKey = decodeXorSlice(xorInfo.values, 24, 20, playKeyMask);

      const uaHits = [];
      for (const clsOff of reader.table(96, 32)) {
        const candidateCls = reader.at(reader.types, reader.u32(clsOff));
        if (!candidateCls.startsWith('Lcom/github/catvod/spider/merge/')) continue;
        let p = reader.u32(clsOff + 24);
        if (!p) continue;
        const counts = [];
        for (let i = 0; i < 4; i++) {
          let n;
          [n, p] = reader.uleb(p);
          if (n > 65536) rejectInvalid();
          counts.push(n);
        }
        for (let i = 0; i < counts[0] + counts[1]; i++) {
          [, p] = reader.uleb(p);
          [, p] = reader.uleb(p);
        }
        let matchingClinit = false;
        for (const count of counts.slice(2)) {
          let idx = 0;
          for (let i = 0; i < count; i++) {
            let delta;
            let codeOff;
            [delta, p] = reader.uleb(p);
            [, p] = reader.uleb(p);
            [codeOff, p] = reader.uleb(p);
            idx += delta;
            const [owner, , name] = reader.at(reader.methods, idx);
            if (owner === candidateCls && name === '<clinit>' && codeOff) {
              const sz = reader.u32(codeOff + 12);
              if (sz >= 14 && reader.u16(codeOff + 16) === 0x0013) {
                const cnt = reader.u16(codeOff + 18);
                if (cnt >= 1600 && cnt <= 1750) matchingClinit = true;
              }
            }
          }
        }
        if (matchingClinit) {
          const hdr = reader.extractXorConstants(candidateCls);
          if (hdr && hdr.maskBySlice.has('1048:117')) {
            const ua = decodeXorSlice(hdr.values, 1048, 117, hdr.maskBySlice.get('1048:117'));
            if (/^Mozilla\/\d/.test(ua) && !/[\r\n\0]/.test(ua)) uaHits.push(ua);
          }
        }
      }
      if (uaHits.length !== 1) rejectInvalid();
      userAgent = uaHits[0];
    }
    const originUrl = parseEndpoint(rawOrigin);
    if (originUrl.pathname !== '/' || originUrl.search || !/^[\x21-\x7e]{20}$/.test(playKey) || /[\r\n]/.test(userAgent)) {
      rejectInvalid();
    }
    return { origin: originUrl.href, playKey, userAgent };
  }

  if (adapter !== 'dm84-v1') rejectInvalid();
  const dmCls = 'Lcom/github/catvod/spider/Dm84;';
  if (!profile && !reader.classMethods(dmCls)) throw Error('guard_artifact_unsupported');
  const fields = reader.literalFields(dmCls);
  if (Object.keys(fields).length !== 2) rejectInvalid();
  const originUrl = parseEndpoint(fields.yq);
  const parserUrl = parseEndpoint(fields.SN);
  if (originUrl.pathname !== '/' || originUrl.search) rejectInvalid();
  return {
    origin: originUrl.origin,
    parser: parserUrl.href,
    parserOrigin: parserUrl.origin,
    userAgent: 'Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36'
  };
}

module.exports = {
  extractKnownPlugin,
  zipMember,
  unwrapGuard,
  Dex,
  crc32,
  adler32,
  MAX,
  FTY_NATIVE_MASKS,
  readFtyGuardArtifact
};
