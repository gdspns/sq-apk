import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { createClient } from '@supabase/supabase-js';

// 持久化策略：配置了 SUPABASE_URL + SUPABASE_SERVICE_KEY 时走 Supabase（表 sqapk_state），
// 否则回退到本地 JSON 文件（仅供本地开发调试；容器部署务必注入 Supabase 环境变量）。
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DATA_DIR = path.join(__dirname, '..', 'data');
const DB_FILE = path.join(DATA_DIR, 'db.json');

const supabaseUrl = process.env.SUPABASE_URL;
const supabaseKey = process.env.SUPABASE_SERVICE_KEY;
const supabase = supabaseUrl && supabaseKey
  ? createClient(supabaseUrl, supabaseKey)
  : null;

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
  if (supabase) {
    const { data, error } = await supabase
      .from('sqapk_state')
      .select('data')
      .eq('id', 'main')
      .maybeSingle();
    if (error) throw error;
    if (data && data.data) {
      cache = data.data;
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
  if (supabase) {
    const { error } = await supabase
      .from('sqapk_state')
      .upsert({ id: 'main', data: cache, updated_at: new Date().toISOString() });
    if (error) throw error;
  } else {
    saveFile(cache);
  }
}
