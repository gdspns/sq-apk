# 授权服务（server/）

发卡监听 APK 的授权控制面。核心原则：**控制面集中（激活/心跳/吊销走这里），数据面直连（到账回调仍直连对方商城）**，不中转收款数据。

## 快速开始

```bash
cd server
npm install

# 启动（会自动生成 data/db.json，含 jwtSecret 和 adminToken）
npm start
# 默认监听 http://localhost:8787（可用环境变量 PORT 覆盖）
```

启动后在浏览器打开 `http://localhost:8787/`（线上即 `https://sq.92fk.top/`），输入启动日志里打印的**管理令牌**即可进入可视化后台，新建/查看/吊销授权。

> 命令行方式仍然可用：`npm run seed -- https://shop.example.com 12 1 2027-01-01`
> 参数: `<site_url> <channel_id> [max_devices] [expires_at_iso，0 或省略=永久]`

首次运行会自动生成 `jwtSecret` 和 `adminToken` 并落盘到 `data/db.json`（该目录已 gitignore，**勿提交**）。

## 管理后台（Web UI）

可视化授权界面（纯静态，无构建步骤），功能：

- **新建授权**：填商城地址、渠道编号、设备数、到期时间，一键生成授权码（明文只显示这一次）。
- **授权列表**：查看每张授权的状态（有效/已吊销/已到期）、绑定设备与最近在线时间。
- **吊销**：按授权或按设备一键吊销。

## 接口

| 方法 | 路径 | 用途 | 鉴权 |
|---|---|---|---|
| GET | `/health` | 存活检查 | 无 |
| POST | `/v1/activate` | 授权码 + 设备 + 公钥 → app_token + 下发配置 | 无 |
| POST | `/v1/heartbeat` | 续期 + 上报用量 + 吊销检查 | `Authorization: Bearer <app_token>` |
| POST | `/v1/verify` | 供对方商城 SDK 轻量校验设备是否有效 | Bearer 或 body `device_id` |
| POST | `/v1/revoke` | 吊销授权/设备（管理端） | `Authorization: Bearer <adminToken>` 或 `X-Admin-Token` |
| POST | `/admin/api/login` | 后台登录校验 | 管理令牌 |
| GET | `/admin/api/licenses` | 授权列表 | 管理令牌 |
| POST | `/admin/api/licenses` | 新建授权，返回明文授权码 | 管理令牌 |
| POST | `/admin/api/licenses/:id/revoke` | 吊销授权 | 管理令牌 |
| POST | `/admin/api/devices/:deviceId/revoke` | 吊销设备 | 管理令牌 |

### activate 示例

```bash
curl -X POST https://sq.92fk.top/v1/activate \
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

## 目录结构

```
server/
├── package.json
├── public/
│   └── index.html  # 管理后台界面（纯静态，无构建步骤）
├── src/
│   ├── store.js    # JSON 文件持久化（生产换数据库）
│   ├── auth.js     # 授权码哈希 + 应用票据签发/校验
│   ├── seed.js     # 命令行签发授权卡（可选，界面已可代替）
│   ├── admin.js    # 管理后台 API
│   └── server.js   # Express 路由 + 静态资源
└── data/           # 运行时生成，含密钥，已 gitignore
```

## 上线前必须补（骨架未做）

- 真数据库替换 `data/db.json`（JSON 文件不支持并发/多实例）。
- HTTPS、接口限流、登录态改进（当前仅用单一 adminToken）、审计日志。
- 应用票据滚动续期策略细化（当前仅靠心跳与 72h 离线宽限兜底）。