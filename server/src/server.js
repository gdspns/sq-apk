import path from 'node:path';
import { fileURLToPath } from 'node:url';
import crypto from 'node:crypto';
import express from 'express';
import { loadDb, saveDb } from './store.js';
import { hashLicenseKey, signAppToken, verifyAppToken, hashPassword } from './auth.js';
import { asyncHandler } from './http.js';
import adminRouter from './admin.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));

const app = express();
app.use(express.json());

// 应用票据（app_token）有效期；设备在宽限期内通过心跳滚动续期。
const TOKEN_TTL_SECONDS = 7 * 24 * 3600;

const nowEpoch = () => Math.floor(Date.now() / 1000);
const bearer = (req) => {
  const h = req.get('Authorization') || '';
  return h.startsWith('Bearer ') ? h.slice(7) : null;
};

function licenseActive(license) {
  return (
    !license.revoked &&
    (license.expiresAt <= 0 || nowEpoch() <= license.expiresAt)
  );
}

// 设备签名校验（ECDSA P-256，DER 签名，与应用侧 SHA256withECDSA 对齐）+ 时间戳防重放。
const CLOCK_SKEW_SECONDS = 300;

function freshTimestamp(t) {
  const n = Number(t);
  return Number.isInteger(n) && Math.abs(nowEpoch() - n) <= CLOCK_SKEW_SECONDS;
}

function verifyDeviceSignature(publicKeyB64, timestamp, deviceId, signatureB64) {
  try {
    const data = Buffer.from(`${timestamp}\n${deviceId}`, 'utf8');
    const key = crypto.createPublicKey({
      key: Buffer.from(publicKeyB64, 'base64'),
      format: 'der',
      type: 'spki',
    });
    return crypto.verify('sha256', data, key, Buffer.from(signatureB64, 'base64'));
  } catch {
    return false;
  }
}

app.get('/health', (_req, res) => res.json({ ok: true }));

// ---- 激活：授权码 + 设备号 + 设备公钥 -> 应用票据 + 下发配置 ----
app.post('/v1/activate', asyncHandler(async (req, res) => {
  const db = await loadDb();
  const { license_key: licenseKey, device_id: deviceId, device_public_key: publicKey } = req.body || {};
  if (!licenseKey || !deviceId || !publicKey) {
    return res.status(400).json({ error: 'missing_fields', message: 'license_key / device_id / device_public_key 必填' });
  }
  const timestamp = req.get('X-Monitor-Timestamp');
  const signature = req.get('X-Monitor-Signature');
  if (!timestamp || !signature) return res.status(400).json({ error: 'signature_required' });
  if (!freshTimestamp(timestamp)) return res.status(401).json({ error: 'stale_timestamp' });
  if (!verifyDeviceSignature(publicKey, timestamp, deviceId, signature)) {
    return res.status(401).json({ error: 'bad_signature' });
  }

  const license = Object.values(db.licenses).find(
    (l) => l.keyHash === hashLicenseKey(String(licenseKey).trim()),
  );
  if (!license) return res.status(401).json({ error: 'invalid_key', message: '授权码无效' });
  if (license.revoked) return res.status(403).json({ error: 'revoked', message: '授权已被吊销' });
  if (license.expiresAt > 0 && nowEpoch() > license.expiresAt) {
    return res.status(403).json({ error: 'expired', message: '授权已到期' });
  }

  const existing = db.devices[deviceId];
  if (existing && existing.licenseId !== license.id) {
    return res.status(409).json({ error: 'device_conflict', message: '该设备已绑定其他授权' });
  }
  if (!existing && license.devices.length >= license.maxDevices) {
    return res.status(409).json({ error: 'device_limit', message: '授权设备数已用满' });
  }

  const now = nowEpoch();
  db.devices[deviceId] = {
    id: deviceId,
    licenseId: license.id,
    publicKey,
    activatedAt: existing ? existing.activatedAt : now,
    lastSeenAt: now,
    revoked: false,
  };
  if (!license.devices.includes(deviceId)) license.devices.push(deviceId);
  await saveDb();

  const appToken = signAppToken(db.meta.jwtSecret, {
    deviceId,
    licenseId: license.id,
    ttlSeconds: TOKEN_TTL_SECONDS,
  });
  res.json({
    app_token: appToken,
    site_url: license.siteUrl,
    channel_id: license.channelId,
    expires_at: license.expiresAt,
    max_devices: license.maxDevices,
  });
}));

// ---- 心跳：续期 + 上报用量 + 吊销检查 ----
app.post('/v1/heartbeat', asyncHandler(async (req, res) => {
  const db = await loadDb();
  const token = bearer(req);
  if (!token) return res.status(401).json({ error: 'no_token' });

  let payload;
  try {
    payload = verifyAppToken(db.meta.jwtSecret, token);
  } catch {
    return res.status(401).json({ error: 'invalid_token' });
  }

  const device = db.devices[payload.sub];
  const license = device && db.licenses[device.licenseId];
  if (!device || !license) {
    return res.status(403).json({ ok: false, revoked: true, active: false });
  }

  const timestamp = req.get('X-Monitor-Timestamp');
  const signature = req.get('X-Monitor-Signature');
  if (!timestamp || !signature) return res.status(400).json({ error: 'signature_required' });
  if (!freshTimestamp(timestamp)) return res.status(401).json({ error: 'stale_timestamp' });
  if (!verifyDeviceSignature(device.publicKey, timestamp, device.id, signature)) {
    return res.status(401).json({ error: 'bad_signature' });
  }

  if (device.revoked || license.revoked) {
    return res.status(403).json({ ok: false, revoked: true, active: false });
  }
  if (license.expiresAt > 0 && nowEpoch() > license.expiresAt) {
    return res.status(403).json({ ok: false, revoked: false, active: false, error: 'expired' });
  }

  device.lastSeenAt = nowEpoch();
  await saveDb();
  res.json({ ok: true, revoked: false, active: true, expires_at: license.expiresAt });
}));

// ---- 校验：供对方商城 SDK 做轻量合法性检查 ----
app.post('/v1/verify', asyncHandler(async (req, res) => {
  const db = await loadDb();
  const token = bearer(req);
  if (token) {
    let payload;
    try {
      payload = verifyAppToken(db.meta.jwtSecret, token);
    } catch {
      return res.status(401).json({ valid: false });
    }
    const device = db.devices[payload.sub];
    const license = device && db.licenses[device.licenseId];
    const active = !!(device && license && !device.revoked && licenseActive(license));
    return res.json({ valid: true, active, device_id: payload.sub });
  }

  // 无票据时按设备号查询，供免登录的轻校验场景。
  const deviceId = (req.body || {}).device_id;
  if (!deviceId) return res.status(400).json({ valid: false, error: 'device_id 必填' });
  const device = db.devices[deviceId];
  const license = device && db.licenses[device.licenseId];
  const active = !!(device && license && !device.revoked && licenseActive(license));
  return res.json({ valid: active, active });
}));

// ---- 吊销（管理端，需管理令牌）----
app.post('/v1/revoke', asyncHandler(async (req, res) => {
  const db = await loadDb();
  const adminToken = bearer(req) || req.get('X-Admin-Token');
  if (!adminToken || adminToken !== db.meta.adminToken) {
    return res.status(401).json({ error: 'unauthorized' });
  }

  const { license_key: licenseKey, device_id: deviceId } = req.body || {};
  if (licenseKey) {
    const license = Object.values(db.licenses).find(
      (l) => l.keyHash === hashLicenseKey(String(licenseKey).trim()),
    );
    if (!license) return res.status(404).json({ error: 'not_found' });
    license.revoked = true;
    await saveDb();
    return res.json({ ok: true, revoked: 'license', id: license.id });
  }
  if (deviceId) {
    const device = db.devices[deviceId];
    if (!device) return res.status(404).json({ error: 'not_found' });
    device.revoked = true;
    await saveDb();
    return res.json({ ok: true, revoked: 'device', id: deviceId });
  }
  return res.status(400).json({ error: 'license_key 或 device_id 二选一' });
}));

// ---- 管理后台（可视化授权界面 + 管理 API）----
app.use('/admin/api', adminRouter);
app.use(express.static(path.join(__dirname, '..', 'public')));

// 全局错误处理：async handler 的 rejection 会落到这里。
app.use((err, _req, res, _next) => {
  console.error(err);
  res.status(500).json({ error: 'internal_error' });
});

// 从环境变量注入管理账号密码（只存哈希，不留明文）。
async function applyAdminCredentials(db) {
  const user = process.env.SQAPK_ADMIN_USER;
  const pass = process.env.SQAPK_ADMIN_PASSWORD;
  const passHash = process.env.SQAPK_ADMIN_PASSWORD_HASH;
  if (user && (pass || passHash)) {
    db.meta.adminUsername = user;
    db.meta.adminPasswordHash = passHash || hashPassword(pass);
    await saveDb();
  }
}

const PORT = process.env.PORT || 8787;
app.listen(PORT, async () => {
  try {
    const db = await loadDb();
    await applyAdminCredentials(db);
    console.log(`license-server listening on http://localhost:${PORT}`);
    console.log(`管理后台: http://localhost:${PORT}/`);
    console.log(`管理账号: ${db.meta.adminUsername || '(未设置账号密码)'}`);
  } catch (e) {
    console.error('启动失败:', e);
    process.exit(1);
  }
});
