import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

// 持久化策略：配置了 SUPABASE_URL + SUPABASE_SERVICE_KEY 时走 Supabase（PostgREST 接口，表 sqapk_state），
// 否则回退到本地 JSON 文件（仅供本地开发调试；容器部署务必注入 Supabase 环境变量）。
// 这里刻意不用 @supabase/supabase-js：新版 supabase-js 会初始化 Realtime/WebSocket，在 Node 18 镜像里直接抛错崩溃。
// 直接用 Node 内置 fetch 打 PostgREST，零依赖、跨 Node 版本稳定。
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DATA_DIR = path.join(__dirname, '..', 'data');
const DB_FILE = path.join(DATA_DIR, 'db.json');

const supabaseUrl = (process.env.SUPABASE_URL || '').replace(/\/+$/, '');
const supabaseKey = process.env.SUPABASE_SERVICE_KEY || '';
const useSupabase = Boolean(supabaseUrl && supabaseKey);

function restHeaders(extra = {}) {
  return {
    apikey: supabaseKey,
    Authorization: `Bearer ${supabaseKey}`,
    'Content-Type': 'application/json',
    ...extra,
  };
}

function emptyDb() {
  return {
    // jwtSecret / adminToken 首次运行自动生成并持久化。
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

function loadFile() {
  try {
    return JSON.parse(fs.readFileSync(DB_FILE, 'utf8'));
  } catch {
    const db = emptyDb();
    saveFile(db);
    return db;
  }
}

function saveFile(db) {
  fs.mkdirSync(DATA_DIR, { recursive: true });
  fs.writeFileSync(DB_FILE, JSON.stringify(db, null, 2), 'utf8');
}

export async function loadDb() {
  if (cache) return cache;
  if (useSupabase) {
    const res = await fetch(`${supabaseUrl}/rest/v1/sqapk_state?select=data&id=eq.main`, {
      headers: restHeaders({ Accept: 'application/json' }),
    });
    if (!res.ok) throw new Error(`supabase load failed: HTTP ${res.status} ${await res.text()}`);
    const rows = await res.json();
    if (rows && rows.length && rows[0].data) {
      cache = rows[0].data;
    } else {
      cache = emptyDb();
      await saveDb();
    }
  } else {
    cache = loadFile();
  }
  return cache;
}

export async function saveDb() {
  if (useSupabase) {
    const res = await fetch(`${supabaseUrl}/rest/v1/sqapk_state`, {
      method: 'POST',
      headers: restHeaders({ Prefer: 'resolution=merge-duplicates' }),
      body: JSON.stringify({ id: 'main', data: cache, updated_at: new Date().toISOString() }),
    });
    if (!res.ok) throw new Error(`supabase save failed: HTTP ${res.status} ${await res.text()}`);
  } else {
    saveFile(cache);
  }
}

/** 当前数据源：'supabase' | 'file'。 */
export function dataSource() {
  return useSupabase ? 'supabase' : 'file';
}

/** 描述外部库状态，供后台「数据源」徽标使用。 */
export async function describeState() {
  if (!useSupabase) return { mode: 'file' };
  try {
    const res = await fetch(`${supabaseUrl}/rest/v1/sqapk_state?select=updated_at&id=eq.main`, {
      headers: restHeaders({ Accept: 'application/json' }),
    });
    if (!res.ok) return { mode: 'supabase', reachable: false, http: res.status };
    const rows = await res.json();
    return { mode: 'supabase', reachable: true, hasRow: rows.length > 0, updatedAt: rows[0] ? rows[0].updated_at : null };
  } catch (e) {
    return { mode: 'supabase', reachable: false, error: String(e && e.message || e) };
  }
}

/** 用一份完整备份覆盖当前数据（后台「导入恢复」用）。会做基本结构校验。 */
export async function replaceDb(newDb) {
  if (!newDb || typeof newDb !== 'object' || !newDb.meta || !newDb.licenses || !newDb.devices) {
    throw new Error('备份文件格式不正确（缺少 meta/licenses/devices）');
  }
  cache = newDb;
  await saveDb();
  return cache;
}
