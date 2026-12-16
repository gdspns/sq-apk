import crypto from 'node:crypto';
import { loadDb, saveDb } from './store.js';
import { hashLicenseKey, generateLicenseKey } from './auth.js';

// 用法: npm run seed -- <site_url> <channel_id> [max_devices] [expires_at_iso]
const [siteUrl, channelIdArg, maxDevicesArg, expiresArg] = process.argv.slice(2);
const channelId = Number(channelIdArg);
const maxDevices = Number(maxDevicesArg || 1);
let expiresAt = 0; // 0 = 永久
if (expiresArg && expiresArg !== '0') {
  expiresAt = Math.floor(new Date(expiresArg).getTime() / 1000);
}

if (!siteUrl || !Number.isInteger(channelId) || channelId <= 0) {
  console.error('用法: npm run seed -- <site_url> <channel_id> [max_devices] [expires_at_iso]');
  console.error('示例: npm run seed -- https://shop.example.com 12 1 2027-01-01');
  process.exit(1);
}
if (expiresArg && expiresArg !== '0' && Number.isNaN(expiresAt)) {
  console.error('expires_at 不是有效日期');
  process.exit(1);
}

const db = await loadDb();
const key = generateLicenseKey();
const id = crypto.randomUUID();

db.licenses[id] = {
  id,
  keyHash: hashLicenseKey(key),
  keyPrefix: key.slice(0, 11), // 仅用于后台展示，不能反推明文
  siteUrl: siteUrl.replace(/\/+$/, ''),
  channelId,
  maxDevices,
  expiresAt,
  revoked: false,
  devices: [],
  createdAt: Math.floor(Date.now() / 1000),
};
await saveDb();

console.log('授权已创建（明文授权码只显示这一次，请保存）:');
console.log('  license_key :', key);
console.log('  site_url    :', db.licenses[id].siteUrl);
console.log('  channel_id  :', channelId);
console.log('  max_devices :', maxDevices);
console.log('  expires_at  :', expiresAt === 0 ? '永久' : new Date(expiresAt * 1000).toISOString());
console.log('');
console.log('管理令牌（调用 /v1/revoke 使用）:', db.meta.adminToken);
console.log('jwtSecret/adminToken 已持久化（配置 Supabase 时存 Supabase，否则存 server/data/db.json）。');