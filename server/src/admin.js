import express from 'express';
import crypto from 'node:crypto';
import { loadDb, saveDb, dataSource, describeState, replaceDb } from './store.js';
import { hashLicenseKey, generateLicenseKey, verifyPassword, signAdminToken, verifyAppToken } from './auth.js';
import { asyncHandler } from './http.js';

const admin = express.Router();
const nowEpoch = () => Math.floor(Date.now() / 1000);

const bearer = (req) => {
  const h = req.get('Authorization') || '';
  return h.startsWith('Bearer ') ? h.slice(7) : null;
};

const requireAdmin = asyncHandler(async (req, res, next) => {
  const db = await loadDb();
  const token = bearer(req) || req.get('X-Admin-Token');
  if (!token) return res.status(401).json({ error: 'unauthorized' });
  if (token === db.meta.adminToken) return next(); // 兼容旧的管理令牌
  try {
    const payload = verifyAppToken(db.meta.jwtSecret, token);
    if (payload.scope === 'admin') return next();
  } catch {
    /* fallthrough to 401 */
  }
  return res.status(401).json({ error: 'unauthorized' });
});

function licenseStatus(license) {
  if (license.revoked) return 'revoked';
  if (license.expiresAt > 0 && nowEpoch() > license.expiresAt) return 'expired';
  return 'active';
}

function presentLicense(db, license) {
  const devices = Object.values(db.devices)
    .filter((d) => d.licenseId === license.id)
    .map((d) => ({
      id: d.id,
      activated_at: d.activatedAt,
      last_seen_at: d.lastSeenAt,
      revoked: d.revoked,
    }));
  return {
    id: license.id,
    key_prefix: license.keyPrefix,
    remark: license.remark || '',
    site_url: license.siteUrl,
    channel_id: license.channelId,
    max_devices: license.maxDevices,
    expires_at: license.expiresAt,
    revoked: license.revoked,
    created_at: license.createdAt,
    status: licenseStatus(license),
    devices,
  };
}

// 登录：支持 账号+密码（返回短期会话票据）；也兼容旧 adminToken。
admin.post('/login', asyncHandler(async (req, res) => {
  const db = await loadDb();
  const { username, password, token: legacyToken } = req.body || {};
  const legacy = bearer(req) || req.get('X-Admin-Token') || legacyToken;

  if (legacy === db.meta.adminToken) {
    const name = db.meta.adminUsername || 'admin';
    return res.json({ ok: true, username: name, token: signAdminToken(db.meta.jwtSecret, { username: name, ttlSeconds: 12 * 3600 }) });
  }
  if (username && password && db.meta.adminUsername && db.meta.adminPasswordHash) {
    if (username === db.meta.adminUsername && verifyPassword(password, db.meta.adminPasswordHash)) {
      return res.json({ ok: true, username, token: signAdminToken(db.meta.jwtSecret, { username, ttlSeconds: 12 * 3600 }) });
    }
  }
  return res.status(401).json({ error: 'unauthorized' });
}));

admin.get('/licenses', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const licenses = Object.values(db.licenses)
    .map((l) => presentLicense(db, l))
    .sort((a, b) => b.created_at - a.created_at);
  res.json({ licenses });
}));

admin.post('/licenses', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const { site_url: siteUrl, channel_id: channelIdRaw, max_devices: maxDevicesRaw, expires_at: expiresRaw, remark: remarkRaw } = req.body || {};

  const site = String(siteUrl || '').trim().replace(/\/+$/, '');
  if (!/^https:\/\//.test(site)) return res.status(400).json({ error: 'site_url 必须以 https:// 开头' });

  const channelId = Number(channelIdRaw);
  if (!Number.isInteger(channelId) || channelId <= 0) return res.status(400).json({ error: 'channel_id 无效' });

  const maxDevices = Number.isInteger(Number(maxDevicesRaw)) && Number(maxDevicesRaw) > 0 ? Number(maxDevicesRaw) : 1;
  const remark = String(remarkRaw || '').trim().slice(0, 120);

  let expiresAt = 0; // 0 = 永久
  if (expiresRaw && expiresRaw !== '0' && expiresRaw !== '') {
    const t = Math.floor(new Date(expiresRaw).getTime() / 1000);
    if (Number.isNaN(t)) return res.status(400).json({ error: 'expires_at 无效' });
    expiresAt = t;
  }

  const key = generateLicenseKey();
  const id = crypto.randomUUID();
  db.licenses[id] = {
    id,
    keyHash: hashLicenseKey(key),
    keyPrefix: key.slice(0, 11),
    remark,
    siteUrl: site,
    channelId,
    maxDevices,
    expiresAt,
    revoked: false,
    devices: [],
    createdAt: nowEpoch(),
  };
  await saveDb();

  res.json({ ok: true, license_key: key, license: presentLicense(db, db.licenses[id]) });
}));

// 修改授权备注（客户名）。
admin.post('/licenses/:id/remark', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const license = db.licenses[req.params.id];
  if (!license) return res.status(404).json({ error: 'not_found' });
  license.remark = String((req.body && req.body.remark) || '').trim().slice(0, 120);
  await saveDb();
  res.json({ ok: true, remark: license.remark });
}));

admin.post('/licenses/:id/revoke', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const license = db.licenses[req.params.id];
  if (!license) return res.status(404).json({ error: 'not_found' });
  license.revoked = true;
  await saveDb();
  res.json({ ok: true, id: license.id });
}));

// 删除授权（彻底移除，连同其已绑定设备记录一并清理）。
admin.delete('/licenses/:id', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const license = db.licenses[req.params.id];
  if (!license) return res.status(404).json({ error: 'not_found' });
  for (const deviceId of license.devices) delete db.devices[deviceId];
  delete db.licenses[req.params.id];
  await saveDb();
  res.json({ ok: true, id: req.params.id });
}));

admin.post('/devices/:deviceId/revoke', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const device = db.devices[req.params.deviceId];
  if (!device) return res.status(404).json({ error: 'not_found' });
  device.revoked = true;
  await saveDb();
  res.json({ ok: true, id: device.id });
}));

// ---- 数据源状态：让后台一眼看出是连上 Supabase 还是退回本地文件 ----
admin.get('/status', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  const state = await describeState();
  res.json({
    mode: dataSource(),
    ...state,
    counts: {
      licenses: Object.keys(db.licenses).length,
      devices: Object.keys(db.devices).length,
    },
  });
}));

// ---- 导出备份：返回完整数据（含 meta，便于整库还原）----
admin.get('/export', requireAdmin, asyncHandler(async (req, res) => {
  const db = await loadDb();
  res.json({ ok: true, exported_at: new Date().toISOString(), data: db });
}));

// ---- 导入恢复：用一份完整备份覆盖当前数据 ----
admin.post('/import', requireAdmin, asyncHandler(async (req, res) => {
  const incoming = (req.body && req.body.data) || req.body;
  try {
    await replaceDb(incoming);
    const db = await loadDb();
    res.json({ ok: true, counts: { licenses: Object.keys(db.licenses).length, devices: Object.keys(db.devices).length } });
  } catch (e) {
    res.status(400).json({ error: e.message || '导入失败' });
  }
}));

export default admin;
