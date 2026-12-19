#!/usr/bin/env node
/**
 * P2-1 E2E 专用静态服务（本地 E2E 套件使用，非生产代码）。
 *
 * <h2>为什么需要它</h2>
 * 前端 `vite.config.ts` 没有 dev proxy，后端也没有 CORS 配置，E2E 需要一个
 * 同源入口把前端产物和 `/api/v1` 放在一起：
 *
 *   GET  /assets/*   → 静态文件（web/dist）
 *   GET  /任意路由    → SPA 回退到 index.html（history 路由）
 *   ANY  /api/**     → 反向代理到后端（原样透传状态码与 Set-Cookie 等响应头）
 *
 * 通常由 `playwright.config.ts` 的 `webServer` 自动启动，不需要手工运行：
 *
 *   E2E_PORT=15250 E2E_API_TARGET=http://127.0.0.1:8081 node scripts/e2e-server.mjs
 */
import http from 'node:http'
import { createReadStream } from 'node:fs'
import { stat } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const WEB_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const ROOT = path.join(WEB_ROOT, 'dist')
const PORT = Number(process.env.E2E_PORT ?? 15250)
const API_TARGET = process.env.E2E_API_TARGET ?? 'http://127.0.0.1:8081'
const UPSTREAM = new URL(API_TARGET)

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.map': 'application/json; charset=utf-8'
}

/** 反向代理：保留方法/头/体，原样回传状态码与响应头（含多条 Set-Cookie）。 */
function proxy(request, response) {
  const target = new URL(request.url, API_TARGET)
  const headers = { ...request.headers, host: UPSTREAM.host }
  const upstream = http.request(
    {
      hostname: UPSTREAM.hostname,
      port: UPSTREAM.port,
      path: target.pathname + target.search,
      method: request.method,
      headers
    },
    (upstreamResponse) => {
      response.writeHead(upstreamResponse.statusCode ?? 502, upstreamResponse.headers)
      upstreamResponse.pipe(response)
    }
  )
  upstream.on('error', (error) => {
    if (!response.headersSent) {
      response.writeHead(502, { 'content-type': 'application/json; charset=utf-8' })
    }
    response.end(JSON.stringify({ code: 50200, message: `upstream error: ${error.message}` }))
  })
  request.pipe(upstream)
}

async function serveStatic(request, response) {
  const url = new URL(request.url, `http://127.0.0.1:${PORT}`)
  let relative = decodeURIComponent(url.pathname)
  if (relative === '/' || relative === '') {
    relative = '/index.html'
  }
  const candidate = path.resolve(ROOT, `.${relative}`)
  const insideRoot = candidate === ROOT || candidate.startsWith(ROOT + path.sep)
  if (!insideRoot) {
    response.writeHead(403).end('forbidden')
    return
  }
  let filePath = candidate
  try {
    const info = await stat(filePath)
    if (info.isDirectory()) {
      filePath = path.join(filePath, 'index.html')
      await stat(filePath)
    }
  } catch {
    // SPA history 路由：无扩展名的路径一律回退到 index.html
    if (path.extname(relative) === '') {
      filePath = path.join(ROOT, 'index.html')
    } else {
      response.writeHead(404).end('not found')
      return
    }
  }
  response.writeHead(200, {
    'content-type': MIME[path.extname(filePath).toLowerCase()] ?? 'application/octet-stream',
    'cache-control': 'no-store'
  })
  createReadStream(filePath).pipe(response)
}

const server = http.createServer((request, response) => {
  const url = request.url ?? '/'
  if (url.startsWith('/api/')) {
    proxy(request, response)
    return
  }
  void serveStatic(request, response)
})

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[e2e-server] listening on http://127.0.0.1:${PORT} (root=${ROOT}, api=${API_TARGET})`)
})
