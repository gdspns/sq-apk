import crypto from 'node:crypto';
import jwt from 'jsonwebtoken';

// 排除易混淆字符（0/O、1/I/L），方便用户手抄。
const ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

export function hashLicenseKey(key) {
  return crypto.createHash('sha256').update(key).digest('hex');
}

// 明文授权码只在 seed 时打印一次，库里只存 sha256 哈希。
export function generateLicenseKey() {
  const group = (len) =>
    Array.from(crypto.randomBytes(len))
      .map((b) => ALPHABET[b % ALPHABET.length])
      .join('');
  return ['DUJIAO', group(4), group(4), group(4), group(4)].join('-');
}

export function signAppToken(secret, { deviceId, licenseId, ttlSeconds }) {
  return jwt.sign({ scope: 'device', lic: licenseId }, secret, {
    subject: deviceId,
    expiresIn: ttlSeconds,
  });
}

export function verifyAppToken(secret, token) {
  return jwt.verify(token, secret);
}