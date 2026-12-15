import express from 'express';
import crypto from 'node:crypto';
import { loadDb, saveDb } from './store.js';
import { hashLicenseKey, generateLicenseKey } from './auth.js';

const admin = express.Router();
const nowEpoch = () => Math.floor(Date.now() / 1000);

const bearer = (req) => {
  const h = req.get('Authorization') || '';
  return h.startsWith('Bearer ') ? h.slice(7) : null;
};

function requireAdmin(req, res, next) {
  const db = loadDb();
  const token = bearer(req) || req.get('X-Admin-Token');
  if (!token || token !== db.meta.adminToken) {
    return res.status(401).json({ error: 'unauthorized' });
  }
  next();
}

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

// 校验管理令牌（前端登录用；adminToken 也可从 data/db.json 的 meta.adminToken 查看）。
admin.post('/login', (req, res) => {
  const db = loadDb();
  const token = bearer(req) || req.get('X-Admin-Token') || (req.body || {}).token;
  if (!token || token !== db.meta.adminToken) return res.status(401).json({ error: 'unauthorized' });
  res.json({ ok: true });
});

admin.get('/licenses', requireAdmin, (req, res) => {
  const db = loadDb();
  const licenses = Object.values(db.licenses)
    .map((l) => presentLicense(db, l))
    .sort((a, b) => b.created_at - a.created_at);
  res.json({ licenses });
});

admin.post('/licenses', requireAdmin, (req, res) => {
  const db = loadDb();
  const { site_url: siteUrl, channel_id: channelIdRaw, max_devices: maxDevicesRaw, expires_at: expiresRaw } = req.body || {};

  const site = String(siteUrl || '').trim().replace(/\/+$/, '');
  if (!/^https:\/\//.test(site)) return res.status(400).json({ error: 'site_url 必须以 https:// 开头' });

  const channelId = Number(channelIdRaw);
  if (!Number.isInteger(channelId) || channelId <= 0) return res.status(400).json({ error: 'channel_id 无效' });

  const maxDevices = Number.isInteger(Number(maxDevicesRaw)) && Number(maxDevicesRaw) > 0 ? Number(maxDevicesRaw) : 1;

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
    siteUrl: site,
    channelId,
    maxDevices,
    expiresAt,
    revoked: false,
    devices: [],
    createdAt: nowEpoch(),
  };
  saveDb();

  res.json({ ok: true, license_key: key, license: presentLicense(db, db.licenses[id]) });
});

admin.post('/licenses/:id/revoke', requireAdmin, (req, res) => {
  const db = loadDb();
  const license = db.licenses[req.params.id];
  if (!license) return res.status(404).json({ error: 'not_found' });
  license.revoked = true;
  saveDb();
  res.json({ ok: true, id: license.id });
});

admin.post('/devices/:deviceId/revoke', requireAdmin, (req, res) => {
  const db = loadDb();
  const device = db.devices[req.params.deviceId];
  if (!device) return res.status(404).json({ error: 'not_found' });
  device.revoked = true;
  saveDb();
  res.json({ ok: true, id: device.id });
});

export default admin;