FROM node:22-alpine

WORKDIR /app

# Render sets PORT dynamically (default 10000)
ENV NODE_ENV=production
ENV PORT=10000

COPY package.json ./
RUN npm install --omit=dev && npm cache clean --force

COPY server.js ./
COPY cast-receiver ./cast-receiver

EXPOSE 10000

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${PORT}/health >/dev/null 2>&1 || exit 1

CMD ["node", "server.js"]
