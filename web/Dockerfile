# ============================================================
# 前端镜像（多阶段：Node 构建 → Nginx 托管静态文件 + 反代后端）
#
# 【生产同源方案】前端不再用 Vite dev server（那是开发用的）。
#   生产：npm run build 产出 dist 静态文件，交给 Nginx 托管；
#   Nginx 同时把 /api/** 反代到后端容器，于是「前后端同源」，
#   CORS 自然不需要，前端代码里的相对路径 /api/** 直接可用。
#   SSE（EventSource）反代需关闭缓冲（proxy_buffering off），见 nginx.conf。
# ============================================================

# ---------- 阶段 1：构建前端 ----------
FROM node:20-alpine AS build
WORKDIR /build

# 先拷依赖清单，单独装依赖（利用层缓存：源码变但依赖没变时不重装）
COPY package.json package-lock.json* ./
RUN npm ci || npm install

# 拷源码构建
COPY . .
RUN npm run build

# ---------- 阶段 2：Nginx 托管 ----------
FROM nginx:1.27-alpine AS runtime

# 清掉默认站点，换成我们的配置
RUN rm -rf /usr/share/nginx/html/*
COPY --from=build /build/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf

EXPOSE 80

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1/ >/dev/null || exit 1

CMD ["nginx", "-g", "daemon off;"]
