import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

// 骨架阶段用单文件 JSON 持久化；上线前换成真正的数据库（如 PostgreSQL/SQLite）。
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DATA_DIR = path.join(__dirname, '..', 'data');
const DB_FILE = path.join(DATA_DIR, 'db.json');

function emptyDb() {
  return {
    // jwtSecret / adminToken 首次运行自动生成并落盘；data/ 已 gitignore，勿提交。
    meta: {
      jwtSecret: crypto.randomBytes(32).toString('hex'),
      adminToken: crypto.randomBytes(24).toString('hex'),
      adminUsername: 'admin',
      adminPasswordHash: null,
    },
    // key: licenseId
    licenses: {},
    // key: deviceId
    devices: {},
  };
}

let cache = null;

export function loadDb() {
  if (cache) return cache;
  try {
    cache = JSON.parse(fs.readFileSync(DB_FILE, 'utf8'));
  } catch {
    cache = emptyDb();
    saveDb();
  }
  return cache;
}

export function saveDb() {
  fs.mkdirSync(DATA_DIR, { recursive: true });
  fs.writeFileSync(DB_FILE, JSON.stringify(cache, null, 2), 'utf8');
}