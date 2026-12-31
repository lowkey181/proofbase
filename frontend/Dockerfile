# 生产环境镜像：构建静态产物并用 Nginx 提供服务（history 回退 + 兼容 SSE 的代理）。
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json .npmrc ./
RUN npm ci --no-audit --no-fund
COPY . .
ARG VITE_API_BASE=
ARG VITE_APP_TITLE=企业知识库问答系统
ENV VITE_API_BASE=${VITE_API_BASE} VITE_APP_TITLE=${VITE_APP_TITLE} VITE_ENABLE_MOCK=false
RUN npm run build

FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
