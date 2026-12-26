// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
'use strict';

const crypto = require('node:crypto');

const B64_CANONICAL = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
const BLOCK_LEN = 128;
const MAX_KEY_BYTES = 2048;
const MAX_ENCRYPT_BYTES = 117;
const MAX_DECRYPT_BYTES = 1024;
const MAX_PLAINTEXT_BYTES = 512;

function decodeStrictBase64(text, limit) {
  if (typeof text !== 'string' || !text || text.length > limit * 2 || !B64_CANONICAL.test(text)) {
    throw new Error('invalid_b64');
  }
  const buf = Buffer.from(text, 'base64');
  if (!buf.length || buf.length > limit || buf.toString('base64') !== text) {
    throw new Error('invalid_b64');
  }
  return buf;
}

function unpadPkcs1Type2(block) {
  if (block.length !== BLOCK_LEN || block[0] !== 0x00 || block[1] !== 0x02) {
    throw new Error('invalid_padding');
  }
  const sep = block.indexOf(0x00, 2);
  if (sep < 10 || sep >= BLOCK_LEN - 1) {
    throw new Error('invalid_padding');
  }
  return block.subarray(sep + 1);
}

module.exports = function rsaPkcs1(operation, keyB64, inputB64) {
  try {
    if (operation !== 'encrypt' && operation !== 'decrypt') {
      throw new Error('bad_op');
    }
    const isEncrypt = operation === 'encrypt';
    const keyDer = decodeStrictBase64(keyB64, MAX_KEY_BYTES);
    const payload = decodeStrictBase64(inputB64, isEncrypt ? MAX_ENCRYPT_BYTES : MAX_DECRYPT_BYTES);

    const keyObj = isEncrypt
      ? crypto.createPublicKey({ key: keyDer, format: 'der', type: 'spki' })
      : crypto.createPrivateKey({ key: keyDer, format: 'der', type: 'pkcs8' });

    const modBits = keyObj.asymmetricKeyDetails && keyObj.asymmetricKeyDetails.modulusLength;
    if (keyObj.asymmetricKeyType !== 'rsa' || (modBits !== 1023 && modBits !== 1024)) {
      throw new Error('bad_key');
    }

    if (isEncrypt) {
      return crypto
        .publicEncrypt({ key: keyObj, padding: crypto.constants.RSA_PKCS1_PADDING }, payload)
        .toString('base64');
    }

    if (payload.length % BLOCK_LEN !== 0) {
      throw new Error('bad_block_len');
    }
    const chunks = [];
    for (let pos = 0; pos < payload.length; pos += BLOCK_LEN) {
      const raw = crypto.privateDecrypt(
        { key: keyObj, padding: crypto.constants.RSA_NO_PADDING },
        payload.subarray(pos, pos + BLOCK_LEN),
      );
      chunks.push(unpadPkcs1Type2(raw));
    }
    const combined = Buffer.concat(chunks);
    if (combined.length > MAX_PLAINTEXT_BYTES) {
      throw new Error('plaintext_too_large');
    }
    return combined.toString('base64');
  } catch (_) {
    throw new Error('drpy_crypto_invalid');
  }
};
