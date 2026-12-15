# 授权服务骨架（server/）

发卡监听 APK 的授权控制面。核心原则：**控制面集中（激活/心跳/吊销走这里），数据面直连（到账回调仍直连对方商城）**，不中转收款数据。

## 快速开始

```bash
cd server
npm install

# 1) 发一张授权卡（明文授权码只打印这一次）
npm run seed -- https://shop.example.com 12 1 2027-01-01
#  参数: <site_url> <channel_id> [max_devices] [expires_at_iso，0 或省略=永久]

# 2) 启动
npm start
# 监听 http://localhost:8787（可用环境变量 PORT 覆盖）
```

首次运行会自动生成 `jwtSecret` 和 `adminToken` 并落盘到 `data/db.json`（该目录已 gitignore，**勿提交**）。

## 接口

| 方法 | 路径 | 用途 | 鉴权 |
|---|---|---|---|
| GET | `/health` | 存活检查 | 无 |
| POST | `/v1/activate` | 授权码 + 设备 + 公钥 → app_token + 下发配置 | 无 |
| POST | `/v1/heartbeat` | 续期 + 上报用量 + 吊销检查 | `Authorization: Bearer <app_token>` |
| POST | `/v1/verify` | 供对方商城 SDK 轻量校验设备是否有效 | Bearer 或 body `device_id` |
| POST | `/v1/revoke` | 吊销授权/设备（管理端） | `Authorization: Bearer <adminToken>` 或 `X-Admin-Token` |

### activate 示例

```bash
curl -X POST http://localhost:8787/v1/activate \
  -H 'Content-Type: application/json' \
  -d '{"license_key":"DUJIAO-XXXX-XXXX-XXXX-XXXX","device_id":"<uuid>","device_public_key":"<base64 X509>"}'
```

返回：

```json
{
  "app_token": "<jwt>",
  "site_url": "https://shop.example.com",
  "channel_id": 12,
  "expires_at": 0,
  "max_devices": 1
}
```

### 吊销示例

```bash
curl -X POST http://localhost:8787/v1/revoke \
  -H 'Authorization: Bearer <adminToken>' \
  -H 'Content-Type: application/json' \
  -d '{"license_key":"DUJIAO-XXXX-XXXX-XXXX-XXXX"}'
```

## 目录结构

```
server/
├── package.json
├── src/
│   ├── store.js    # JSON 文件持久化（生产换数据库）
│   ├── auth.js     # 授权码哈希 + 应用票据签发/校验
│   ├── seed.js     # 签发授权卡（打印一次明文）
│   └── server.js   # Express 路由
└── data/           # 运行时生成，含密钥，已 gitignore
```

## 上线前必须补（骨架未做）

- 真数据库替换 `data/db.json`（JSON 文件不支持并发/多实例）。
- HTTPS、接口限流、登录态、审计日志。
- license 管理后台界面。
- 应用票据滚动续期策略细化（当前仅靠心跳与 72h 离线宽限兜底）。