# 授权服务（server/）的容器镜像。
# 仓库根目录是 Android 项目，minipaas 无法自动识别，故用本 Dockerfile 明确构建 Node 服务。
FROM node:18-alpine

WORKDIR /app

# 先复制依赖清单以利用镜像层缓存
COPY server/package.json server/package-lock.json ./
RUN npm install --omit=dev --no-fund --no-audit

# 再复制运行时需要的源码与静态资源（不复制 node_modules / data）
COPY server/src ./src
COPY server/public ./public

ENV PORT=8787
EXPOSE 8787

CMD ["node", "src/server.js"]