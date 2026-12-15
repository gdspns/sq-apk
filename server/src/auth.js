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

// 管理后台账号密码：scrypt 加盐哈希，不引入额外依赖。
export function hashPassword(password) {
  const salt = crypto.randomBytes(16).toString('hex');
  const hash = crypto.scryptSync(password, salt, 64).toString('hex');
  return `${salt}:${hash}`;
}

export function verifyPassword(password, stored) {
  const [salt, hash] = String(stored || '').split(':');
  if (!salt || !hash) return false;
  const test = crypto.scryptSync(password, salt, 64).toString('hex');
  const a = Buffer.from(hash, 'hex');
  const b = Buffer.from(test, 'hex');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

export function signAdminToken(secret, { username, ttlSeconds }) {
  return jwt.sign({ scope: 'admin', username }, secret, { expiresIn: ttlSeconds });
}