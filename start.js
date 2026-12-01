#!/usr/bin/env node
'use strict'

/**
 * refine-loop 本地开发启动脚本（零依赖，Node 18+）
 *
 * 用法：
 *   node start.js               不带参数：显示帮助信息
 *   node start.js all           前后端一起启动：先编译/启动后端，等 /api/health 就绪后再起前端
 *   node start.js backend       只启动后端（源码比 jar 新时自动重新编译）
 *   node start.js frontend      只启动前端（缺 node_modules 时自动 npm install）
 *   node start.js build         只编译/打包后端（跳过测试）
 *   node start.js build --test  只编译后端并跑全量测试
 *   node start.js help          显示帮助信息（同 -h / --help）
 *
 * 端口清理：
 *   启动 backend/frontend 前自动检测端口占用（8080 / 5173），
 *   若被占用则结束占用进程后再启动，兼容 macOS/Linux 与 Windows。
 *
 * 可选参数：
 *   --build   强制重新编译后端，忽略增量判断
 *
 * 环境变量：
 *   BACKEND_PROFILE  后端 profile，默认 dev
 *   JAVA_HOME        指定 JDK 目录（默认使用 PATH 中的 java）
 */

const fs = require('node:fs')
const path = require('node:path')
const os = require('node:os')
const http = require('node:http')
const { spawn, spawnSync } = require('node:child_process')

const ROOT = __dirname
const FRONTEND_DIR = path.join(ROOT, 'frontend')
const TARGET_DIR = path.join(ROOT, 'target')

const IS_WIN = process.platform === 'win32'
const BACKEND_PORT = 8080
const FRONTEND_PORT = 5173
const BACKEND_PROFILE = process.env.BACKEND_PROFILE || 'dev'
const HEALTH_URL = `http://127.0.0.1:${BACKEND_PORT}/api/health`
const HEALTH_TIMEOUT_MS = 180_000

const C = {
  reset: '\x1b[0m',
  dim: '\x1b[2m',
  red: '\x1b[31m',
  green: '\x1b[32m',
  yellow: '\x1b[33m',
  blue: '\x1b[34m',
  magenta: '\x1b[35m',
  cyan: '\x1b[36m'
}

const children = []
let shuttingDown = false
let mvnCache

// ---------------------------------------------------------------- 基础工具

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

function log(msg) {
  console.log(msg)
}

function tag(name, color) {
  return `${color}[${name}]${C.reset}`
}

function safeReaddir(dir) {
  try {
    return fs.readdirSync(dir)
  } catch {
    return []
  }
}

function isFile(p) {
  try {
    return fs.statSync(p).isFile()
  } catch {
    return false
  }
}

/** 命令行 token 转义：含空格/引号时按平台加引号 */
function q(token) {
  if (!/[\s"']/.test(token)) return token
  return IS_WIN ? `"${token}"` : `'${token.replace(/'/g, `'\\''`)}'`
}

function buildCmd(parts) {
  return parts.map(q).join(' ')
}

// ---------------------------------------------------------------- 子进程

function pipeWithPrefix(child, name, color) {
  const forward = (stream, isStderr) => {
    let buffer = ''
    stream.setEncoding('utf8')
    stream.on('data', (chunk) => {
      buffer += chunk
      const lines = buffer.split(/\r?\n/)
      buffer = lines.pop()
      for (const line of lines) {
        process[isStderr ? 'stderr' : 'stdout'].write(`${tag(name, color)} ${line}\n`)
      }
    })
  }
  if (child.stdout) forward(child.stdout, false)
  if (child.stderr) forward(child.stderr, true)
}

/**
 * 启动一个长驻子进程。Windows 走 cmd.exe（/s /c + 原样参数），
 * 以便正确执行 mvn.cmd / npm.cmd 这类批处理包装器。
 */
function spawnLine(name, color, commandLine, cwd) {
  const env = { ...process.env, FORCE_COLOR: '1' }
  const child = IS_WIN
    ? spawn('cmd.exe', ['/d', '/s', '/c', commandLine], {
        cwd,
        env,
        stdio: ['ignore', 'pipe', 'pipe'],
        windowsVerbatimArguments: true
      })
    : spawn('sh', ['-c', commandLine], { cwd, env, stdio: ['ignore', 'pipe', 'pipe'] })

  pipeWithPrefix(child, name, color)
  child.on('error', (err) => {
    log(`${tag(name, color)} ${C.red}启动失败：${err.message}${C.reset}`)
  })
  children.push(child)
  return child
}

/** 同步执行一条命令并等待结束（用于编译、npm install） */
function runLineSync(commandLine, cwd) {
  const result = IS_WIN
    ? spawnSync('cmd.exe', ['/d', '/s', '/c', commandLine], {
        cwd,
        stdio: 'inherit',
        windowsVerbatimArguments: true,
        env: { ...process.env, FORCE_COLOR: '1' }
      })
    : spawnSync('sh', ['-c', commandLine], {
        cwd,
        stdio: 'inherit',
        env: { ...process.env, FORCE_COLOR: '1' }
      })
  return result.status === 0
}

function killTree(child) {
  if (!child || child.exitCode !== null || child.killed) return
  if (IS_WIN) {
    spawnSync('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore' })
  } else {
    try {
      process.kill(child.pid, 'SIGTERM')
    } catch {
      /* 进程已退出 */
    }
  }
}

function shutdown(code = 0) {
  if (shuttingDown) return
  shuttingDown = true
  log(`\n${C.yellow}正在停止所有子进程…${C.reset}`)
  for (const child of children) killTree(child)
  setTimeout(() => process.exit(code), 500)
}

process.on('SIGINT', () => shutdown(0))
process.on('SIGTERM', () => shutdown(0))

// ---------------------------------------------------------------- 端口清理

/** 同步等待（Node 主线程下用 Atomics.wait 实现真正的阻塞 sleep） */
function waitSync(ms) {
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms)
}

/**
 * 查询处于 LISTEN 状态并占用指定端口的进程 PID 列表。
 * macOS/Linux 用 lsof；Windows 用 netstat 解析（只认 LISTENING 行，
 * 且本地地址以 :port 结尾，避免误匹配远程端口）。
 */
function findPidsListeningOn(port) {
  if (IS_WIN) {
    const res = spawnSync('netstat', ['-ano', '-p', 'tcp'], { encoding: 'utf8' })
    const out = res.stdout || ''
    const pids = new Set()
    for (const line of out.split(/\r?\n/)) {
      const cols = line.trim().split(/\s+/)
      // 格式：协议  本地地址  远程地址  状态  PID
      if (cols.length >= 5 && cols[3] === 'LISTENING' && cols[1].endsWith(`:${port}`)) {
        const pid = Number(cols[cols.length - 1])
        if (Number.isInteger(pid) && pid > 0) pids.add(pid)
      }
    }
    return [...pids]
  }
  // 注意顺序：-i 必须紧跟地址（否则 lsof 会把下一个参数当作 -i 的值吞掉）；
  // -sTCP:LISTEN 过滤掉"连接过该端口"的无辜进程，只保留真正监听端口的进程
  const res = spawnSync('lsof', ['-t', '-i', `tcp:${port}`, '-sTCP:LISTEN', '-P', '-n'], { encoding: 'utf8' })
  // lsof 无匹配时以非 0 退出但 stdout 为空，属正常情况
  return (res.stdout || '')
    .split(/\r?\n/)
    .map((s) => Number(s.trim()))
    .filter((pid) => Number.isInteger(pid) && pid > 0)
}

/** 结束单个进程：Windows 走 taskkill 连同子进程强杀，Unix 先礼后兵（SIGTERM → SIGKILL） */
function killPid(pid) {
  if (IS_WIN) {
    spawnSync('taskkill', ['/pid', String(pid), '/T', '/F'], { stdio: 'ignore' })
    return
  }
  try {
    process.kill(pid, 'SIGTERM')
  } catch {
    /* 进程已退出 */
  }
}

/** 强制结束单个进程（兜底路径） */
function forceKillPid(pid) {
  if (IS_WIN) {
    spawnSync('taskkill', ['/pid', String(pid), '/T', '/F'], { stdio: 'ignore' })
  } else {
    try {
      process.kill(pid, 'SIGKILL')
    } catch {
      /* 进程已退出 */
    }
  }
}

/**
 * 启动前释放端口：若被占用则结束占用进程并等待端口真正释放，
 * 仍占用则返回 false（由调用方决定终止启动）。
 */
function freePort(port, label) {
  const pids = findPidsListeningOn(port)
  if (pids.length === 0) return true

  log(`\n${C.yellow}⚠ 端口 ${port}（${label}）被占用，正在结束占用进程：PID ${pids.join(', ')}${C.reset}`)
  for (const pid of pids) killPid(pid)
  waitSync(800)

  const survivors = findPidsListeningOn(port)
  if (survivors.length > 0) {
    log(`${C.yellow}  部分进程未响应 SIGTERM，强制结束：PID ${survivors.join(', ')}${C.reset}`)
    for (const pid of survivors) forceKillPid(pid)
    waitSync(500)
  }

  if (findPidsListeningOn(port).length > 0) {
    log(`${C.red}✖ 端口 ${port} 仍被占用，无法启动${label}${C.reset}`)
    return false
  }
  log(`${C.green}✔ 端口 ${port} 已释放${C.reset}`)
  return true
}

// ---------------------------------------------------------------- Maven / 构建

function onPath(exe) {
  const probe = spawnSync(IS_WIN ? 'where' : 'which', [exe], { stdio: 'ignore' })
  return probe.status === 0
}

function firstExisting(paths) {
  for (const p of paths) if (isFile(p)) return p
  return null
}

/**
 * 定位 Maven：本机 mvn 不在 PATH 上，因此依次尝试
 * MAVEN_HOME/M2_HOME → PATH → ~/.m2/wrapper/dists → IntelliJ 内置 Maven。
 */
function resolveMvn() {
  if (mvnCache !== undefined) return mvnCache
  const exe = IS_WIN ? 'mvn.cmd' : 'mvn'
  const candidates = []

  for (const home of [process.env.MAVEN_HOME, process.env.M2_HOME]) {
    if (home) candidates.push(path.join(home, 'bin', exe))
  }

  const dists = path.join(os.homedir(), '.m2', 'wrapper', 'dists')
  for (const dist of safeReaddir(dists)) {
    const distDir = path.join(dists, dist)
    for (const hash of safeReaddir(distDir)) {
      const hashDir = path.join(distDir, hash)
      for (const mavenHome of safeReaddir(hashDir)) {
        candidates.push(path.join(hashDir, mavenHome, 'bin', exe))
      }
    }
  }

  if (IS_WIN) {
    const jetbrains = 'C:\\Program Files\\JetBrains'
    for (const ide of safeReaddir(jetbrains)) {
      candidates.push(path.join(jetbrains, ide, 'plugins', 'maven', 'lib', 'maven3', 'bin', 'mvn.cmd'))
    }
  }

  mvnCache = firstExisting(candidates) || (onPath('mvn') ? exe : null)
  if (!mvnCache) {
    log(`${C.red}未找到 Maven。请安装 Maven 或设置 MAVEN_HOME 环境变量。${C.reset}`)
  }
  return mvnCache
}

/** 递归求目录/文件中最新的修改时间 */
function newestMtime(target) {
  let newest = 0
  const stack = [target]
  while (stack.length) {
    const p = stack.pop()
    let stat
    try {
      stat = fs.statSync(p)
    } catch {
      continue
    }
    if (stat.isDirectory()) {
      for (const name of safeReaddir(p)) stack.push(path.join(p, name))
    } else if (stat.mtimeMs > newest) {
      newest = stat.mtimeMs
    }
  }
  return newest
}

function findJar() {
  const jars = safeReaddir(TARGET_DIR)
    .filter((f) => /^refine-loop-.*\.jar$/.test(f))
    .map((f) => path.join(TARGET_DIR, f))
  if (jars.length === 0) return null
  return jars.sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs)[0]
}

function needsBuild() {
  const jar = findJar()
  if (!jar) return true
  const jarTime = fs.statSync(jar).mtimeMs
  const inputs = [path.join(ROOT, 'pom.xml'), path.join(ROOT, 'db', 'schema.sql'), path.join(ROOT, 'src', 'main')]
  const newest = Math.max(...inputs.filter((p) => fs.existsSync(p)).map(newestMtime))
  return newest > jarTime
}

function buildBackend({ runTests }) {
  const mvn = resolveMvn()
  if (!mvn) return false

  const args = runTests ? ['-B', 'package'] : ['-B', '-DskipTests', 'package']
  const commandLine = buildCmd([mvn, ...args])
  log(`\n${C.cyan}▶ 编译后端${C.reset} ${C.dim}(${runTests ? '含测试' : '跳过测试'})${C.reset}`)
  log(`${C.dim}$ ${commandLine}${C.reset}\n`)

  const ok = runLineSync(commandLine, ROOT)
  if (!ok) log(`${C.red}✖ 后端编译失败${C.reset}`)
  return ok
}

function ensureJar(forceBuild) {
  if (forceBuild || needsBuild()) {
    if (!buildBackend({ runTests: false })) return null
  }
  const jar = findJar()
  if (!jar) {
    log(`${C.red}未找到 target/refine-loop-*.jar，请先执行 node start.js build${C.reset}`)
    return null
  }
  return jar
}

// ---------------------------------------------------------------- 前端

function ensureFrontendDeps() {
  if (fs.existsSync(path.join(FRONTEND_DIR, 'node_modules'))) return true
  log(`\n${C.cyan}▶ 安装前端依赖${C.reset} ${C.dim}(frontend/node_modules 不存在)${C.reset}\n`)
  const ok = runLineSync(buildCmd(['npm', 'install']), FRONTEND_DIR)
  if (!ok) log(`${C.red}✖ npm install 失败${C.reset}`)
  return ok
}

// ---------------------------------------------------------------- 启动项

function startBackend(forceBuild) {
  const jar = ensureJar(forceBuild)
  if (!jar) return null

  const javaExe = process.env.JAVA_HOME
    ? path.join(process.env.JAVA_HOME, 'bin', IS_WIN ? 'java.exe' : 'java')
    : 'java'
  const commandLine = buildCmd([javaExe, '-jar', jar, `--spring.profiles.active=${BACKEND_PROFILE}`])

  log(`\n${C.cyan}▶ 启动后端${C.reset} ${C.dim}profile=${BACKEND_PROFILE}  jar=${path.basename(jar)}${C.reset}`)
  log(`${C.dim}$ ${commandLine}${C.reset}\n`)
  return spawnLine('backend', C.blue, commandLine, ROOT)
}

function startFrontend() {
  if (!ensureFrontendDeps()) return null

  const commandLine = buildCmd(['npm', 'run', 'dev'])
  log(`\n${C.cyan}▶ 启动前端${C.reset} ${C.dim}(vite dev server)${C.reset}`)
  log(`${C.dim}$ ${commandLine}${C.reset}\n`)
  return spawnLine('frontend', C.magenta, commandLine, FRONTEND_DIR)
}

function pingHealth() {
  return new Promise((resolve) => {
    const req = http.get(HEALTH_URL, { timeout: 1000 }, (res) => {
      res.resume()
      resolve(res.statusCode === 200)
    })
    req.on('timeout', () => {
      req.destroy()
      resolve(false)
    })
    req.on('error', () => resolve(false))
  })
}

/** 等后端健康检查通过；后端进程提前退出则返回 'dead' */
async function waitForBackend(child) {
  log(`\n${C.dim}等待后端就绪：${HEALTH_URL}（最长 ${HEALTH_TIMEOUT_MS / 1000}s）${C.reset}`)
  const started = Date.now()
  while (Date.now() - started < HEALTH_TIMEOUT_MS) {
    if (shuttingDown) return 'aborted'
    if (child && child.exitCode !== null) return 'dead'
    if (await pingHealth()) {
      log(`\n${C.green}✔ 后端已就绪${C.reset}`)
      return 'ready'
    }
    process.stdout.write(`${C.dim}.${C.reset}`)
    await sleep(1000)
  }
  log(`\n${C.red}✖ 等待后端超时${C.reset}`)
  return 'timeout'
}

function printEndpoints(withFrontend) {
  log(`\n${C.green}━━ refine-loop 已启动 ━━${C.reset}`)
  log(`  后端 API   ${C.blue}http://127.0.0.1:${BACKEND_PORT}/api${C.reset}`)
  log(`  健康检查   ${C.blue}${HEALTH_URL}${C.reset}`)
  log(`  API 文档   ${C.blue}http://127.0.0.1:${BACKEND_PORT}/swagger-ui.html${C.reset}`)
  if (withFrontend) log(`  前端页面   ${C.magenta}http://127.0.0.1:${FRONTEND_PORT}${C.reset}`)
  log(`${C.dim}  按 Ctrl+C 停止${C.reset}\n`)
}

// ---------------------------------------------------------------- 入口

function usage() {
  log(`
${C.cyan}refine-loop 开发启动器${C.reset}

${C.dim}用法：node start.js <命令>${C.reset}

  ${C.green}all${C.reset}                前后端一起启动（后端就绪后再起前端）
  ${C.green}backend${C.reset} / ${C.green}be${C.reset}       只启动后端（源码比 jar 新时自动重新编译）
  ${C.green}frontend${C.reset} / ${C.green}fe${C.reset}      只启动前端（缺 node_modules 时自动 npm install）
  ${C.green}build${C.reset}              只编译后端（跳过测试）
  ${C.green}build --test${C.reset}       只编译后端并跑全量测试
  ${C.green}help${C.reset} / ${C.green}-h${C.reset} / ${C.green}--help${C.reset}   显示本帮助

${C.dim}可选参数：${C.reset}
  --build              强制重新编译后端，忽略增量判断

${C.dim}环境变量：${C.reset}
  BACKEND_PROFILE      后端 profile，默认 dev
  JAVA_HOME            指定 JDK 目录（默认使用 PATH 中的 java）

${C.dim}示例：${C.reset}
  node start.js all            # 一键起前后端
  node start.js build --test   # 编译并跑全量测试
  node start.js fe             # 只起前端（后端已在别处运行时）
`)
}

async function main() {
  const argv = process.argv.slice(2)
  const flags = new Set(argv.filter((a) => a.startsWith('-')))
  const command = argv.find((a) => !a.startsWith('-'))
  const forceBuild = flags.has('--build')

  // 无任何位置参数（node start.js）或显式请求帮助时，只输出帮助信息，不启动任何进程
  if (!command || flags.has('-h') || flags.has('--help') || command === 'help') {
    usage()
    return
  }

  switch (command) {
    case 'all': {
      if (!freePort(BACKEND_PORT, '后端')) process.exit(1)
      if (!freePort(FRONTEND_PORT, '前端')) process.exit(1)
      const backend = startBackend(forceBuild)
      if (!backend) process.exit(1)

      backend.on('exit', (code) => {
        if (!shuttingDown) {
          log(`\n${C.red}后端进程退出（code=${code}），一并停止前端${C.reset}`)
          shutdown(code === 0 ? 0 : 1)
        }
      })

      const state = await waitForBackend(backend)
      if (state !== 'ready') {
        shutdown(1)
        return
      }

      const frontend = startFrontend()
      if (!frontend) {
        shutdown(1)
        return
      }
      frontend.on('exit', (code) => {
        if (!shuttingDown) {
          log(`\n${C.yellow}前端进程退出（code=${code}）${C.reset}`)
        }
      })

      printEndpoints(true)
      break
    }

    case 'backend':
    case 'be': {
      if (!freePort(BACKEND_PORT, '后端')) process.exit(1)
      const backend = startBackend(forceBuild)
      if (!backend) process.exit(1)
      backend.on('exit', (code) => {
        if (!shuttingDown) shutdown(code === 0 ? 0 : 1)
      })
      printEndpoints(false)
      break
    }

    case 'frontend':
    case 'fe': {
      if (!freePort(FRONTEND_PORT, '前端')) process.exit(1)
      const frontend = startFrontend()
      if (!frontend) process.exit(1)
      frontend.on('exit', (code) => {
        if (!shuttingDown) shutdown(code === 0 ? 0 : 1)
      })
      log(`\n${C.green}前端开发服务器启动中：${C.magenta}http://127.0.0.1:${FRONTEND_PORT}${C.reset}${C.dim}（/api 代理到 8080）${C.reset}`)
      log(`${C.dim}按 Ctrl+C 停止${C.reset}\n`)
      break
    }

    case 'build': {
      const ok = buildBackend({ runTests: flags.has('--test') })
      process.exit(ok ? 0 : 1)
      break
    }

    default:
      log(`${C.red}未知命令：${command}${C.reset}`)
      usage()
      process.exit(1)
  }
}

main().catch((err) => {
  log(`${C.red}启动脚本异常：${err.stack || err.message}${C.reset}`)
  shutdown(1)
})
