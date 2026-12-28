#!/usr/bin/env node
/**
 * install-dsh.mjs — 设备端官方安装/更新 DeepSeek Harness (dsh)。
 *
 * 与旧版不同：
 *   1) dsh 本体不再克隆 deepseek-harness 源码/解压 prebuilt 源码树，
 *      而是通过 npm 官方包 `@deepseek-ai/dsh` 安装/更新到 DSH_PREFIX。
 *   2) 内置插件（third_party 下随 APK 分发的构建产物）通过官方
 *      `dsh plugin --profile web add <path>` 安装。
 *   3) 本脚本只处理随 APK 内置的插件源；routing-suite 特殊安装通道已随
 *      dsh-super-injector 退役，不再随包提供。
 *
 * 用法：
 *   node install-dsh.mjs                # 完整安装/更新 dsh + 装配内置插件
 *   node install-dsh.mjs --plugins-only # 跳过 npm 更新，只重新装配内置插件
 *
 * 环境变量：
 *   HOME / NODE_BIN / NPM_BIN / DSH_PREFIX / DSH_PROFILE / DSH_PREBUILT
 *   DSH_PLUGINS_DIR / DSH_NODE_MEM / NPM_REGISTRY
 *   DSH_NPM_TIMEOUT_MS / DSH_PLUGIN_TIMEOUT_MS（子进程硬超时，防网络卡死）
 */
import { existsSync, writeFileSync, mkdirSync, readFileSync, readdirSync, rmSync, cpSync, chmodSync, symlinkSync, readlinkSync } from 'node:fs';
import { join, dirname, normalize } from 'node:path';
import { spawnSync } from 'node:child_process';
import { gunzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';

const HOME = process.env.HOME || '/data/user/0/com.dsh.launcher/files';
// 显式文件根：不依赖调用方是否导出 HOME（契约加固，P1）——所有状态路径由此派生
const FILES_DIR = dirname(process.env.DSH_PREFIX || join(HOME, 'dsh-prefix'));
const NODE_BIN = process.env.NODE_BIN || join(FILES_DIR, 'node/bin/node');
const NPM_BIN = process.env.NPM_BIN || join(FILES_DIR, 'node/bin/npm');
const DSH_PREFIX = process.env.DSH_PREFIX || join(HOME, 'dsh-prefix');
// 与 Kotlin DshRuntimeSpec 共用同一份 asset；不在这里再写一个 DSH 版本常量。
const RUNTIME_SPEC_PATH = process.env.DSH_RUNTIME_SPEC || join(dirname(fileURLToPath(import.meta.url)), 'dsh-runtime.json');
const RUNTIME_SPEC = (() => { try { return JSON.parse(readFileSync(RUNTIME_SPEC_PATH, 'utf8')); } catch { return {}; } })();
const DSH_PROFILE = process.env.DSH_PROFILE || 'web';
const PREBUILT = process.env.DSH_PREBUILT || '';
const DSH_APK_VER = process.env.DSH_APK_VER || '';
const PLUGINS_DIR = process.env.DSH_PLUGINS_DIR || join(FILES_DIR, 'plugins');
const EXTRA_PLUGINS_SRC = process.env.DSH_EXTRA_PLUGINS_SRC || join(FILES_DIR, 'extra-plugins');
const TOOLS = join(FILES_DIR, '.tools');
const TERMUX = process.env.TERMUX_PREFIX || join(FILES_DIR, 'termux/usr');
const REGISTRY = process.env.NPM_REGISTRY || 'https://registry.npmmirror.com';
const REGISTRY_FALLBACK = process.env.NPM_REGISTRY_FALLBACK || 'https://registry.npmjs.org';
const PNPM_VERSION = '11.7.0';
// 防卡死：所有子进程都有硬超时；npm 网络层自带重试/超时，避免 TCP 半开连接无限等待
const NPM_TIMEOUT_MS = Number(process.env.DSH_NPM_TIMEOUT_MS || 15 * 60_000);
const PLUGIN_TIMEOUT_MS = Number(process.env.DSH_PLUGIN_TIMEOUT_MS || 5 * 60_000);
const NPM_NET_ARGS = [
  '--prefer-offline',
  // 非 TTY 下让 npm 逐请求输出（等价于 _logs 里的 http fetch 行），避免长阶段静默被误判卡死
  '--loglevel=notice',
  '--fetch-timeout=120000',
  '--fetch-retries=5',
  '--fetch-retry-mintimeout=2000',
  '--fetch-retry-maxtimeout=60000',
];
const OUT = join(FILES_DIR, 'install_log.txt');
const OUT_SHARED = '/sdcard/Download/DshLauncher/install_log.txt';
// 随 APK 默认装配的精简集合：只保留平台基础能力与不可替代的价值功能。
const BUILTIN_PLUGINS = [
  'dsh-web-mobile',
  'dsh-net-proxy',
  'dsh-status-bridge',
  'dsh-android-links',
  'dsh-advisor-mobile-patch',
  'dsh-android-control',
];
const BUILTIN_NAMES = new Set([
  'dsh-web-mobile',
  'dsh-net-proxy',
  '@dsh-external/dsh-status-bridge',
  '@dsh-external/dsh-android-links',
  '@dsh-external/dsh-advisor-mobile-patch',
  '@dsh-external/dsh-android-control',
]);
const BUILTIN_IDS = new Set([
  'dsh-web-mobile',
  'net-proxy',
  'dsh-status-bridge',
  'dsh-android-links',
  'dsh-advisor-mobile-patch',
  'dsh-android-control',
]);
// 退役插件：不再随包、不再默认装配；保留包名/旧 patch id 仅用于原位升级清理。
const RETIRED_BUILTINS = [
  // 2026-12-21：移动端适配上游已改名 dsh-web-mobile 并重构至 3.x；旧 @dsh-external/dsh-mobile-nav 先官方注销再删除。
  { dir: 'dsh-mobile-nav', names: ['@dsh-external/dsh-mobile-nav'], ids: ['dsh-mobile-nav'] },
  { dir: 'dsh-llm-codebuddy', names: ['dsh-llm-codebuddy'], ids: ['llm-codebuddy'] },
  { dir: 'dsh-provider-headers', names: ['dsh-provider-headers'], ids: ['provider-headers'] },
  { dir: 'dsh-vision', names: ['@dsh-external/dsh-vision'], ids: ['dsh-vision'] },
  { dir: 'dsh-super-injector', names: ['@dsh-external/dsh-super-injector'], ids: ['dsh-super-injector'] },
];
const RETIRED_NAMES = new Set(RETIRED_BUILTINS.flatMap((r) => r.names));
const RETIRED_IDS = new Set(RETIRED_BUILTINS.flatMap((r) => r.ids));
function log(m) {
  const l = `${new Date().toISOString()} [install] ${m}`;
  console.log(l);
  try { writeFileSync(OUT, l + '\n', { flag: 'a' }); } catch {}
  try { if (process.env.DSH_SHARED_LOG === '1') writeFileSync(OUT_SHARED, l + '\n', { flag: 'a' }); } catch {}
}

function runEx(cmd, args, opts = {}) {
  const timeoutMs = opts.timeoutMs ?? 10 * 60_000;
  const started = Date.now();
  log('$ ' + cmd + ' ' + args.join(' ') + ` (timeout=${Math.round(timeoutMs / 1000)}s)`);
  const { timeoutMs: _ignored, ...spawnOpts } = opts;
  // stdin 用 ignore：子进程任何交互式提示都会立刻读到 EOF 而不是永远等待
  const r = spawnSync(cmd, args, {
    stdio: ['ignore', 'inherit', 'inherit'],
    timeout: timeoutMs,
    killSignal: 'SIGKILL',
    ...spawnOpts,
  });
  const sig = r.signal ? ' signal=' + r.signal : '';
  const err = r.error ? ' error=' + r.error.message : '';
  const secs = ((Date.now() - started) / 1000).toFixed(1);
  log(`exit=${r.status}${sig}${err} (${cmd}, ${secs}s)`);
  if (r.error && /timed out|timeout/i.test(String(r.error.message))) {
    log('TIMEOUT: 子进程超时被强制结束，请检查网络后重试');
  }
  return { ok: r.status === 0, status: r.status, signal: r.signal, error: r.error ? String(r.error.message) : '' };
}

function run(cmd, args, opts = {}) {
  return runEx(cmd, args, opts).ok;
}

function isOom(r) {
  return r != null && (r.status === 134 || r.signal === 'SIGABRT' || /heap out of memory/i.test(r.error || ''));
}

function envBase(extra = {}) {
  const pnpmDirs = [
    join(FILES_DIR, '.tools', 'bin'),
    join(FILES_DIR, '.tools', 'lib/node_modules/.bin'),
    join(FILES_DIR, '.tools', 'lib/node_modules/pnpm/bin'),
  ];
  const termuxReady = existsSync(join(TERMUX, 'bin/bash'));
  const termuxDirs = termuxReady
    ? [join(TERMUX, 'bin'), join(TERMUX, 'bin/applets'), join(TERMUX, 'local/bin')]
    : [];
  const pathParts = [...termuxDirs, join(FILES_DIR, 'node/bin')];
  for (const d of pnpmDirs) if (existsSync(d)) pathParts.push(d);
  pathParts.push('/system/bin', '/bin', '/usr/bin');
  const gitConfig = join(FILES_DIR, '.gitconfig');
  try {
    if (!existsSync(gitConfig)) writeFileSync(gitConfig, '');
  } catch {}
  const env = {
    ...process.env,
    LD_LIBRARY_PATH: termuxReady
      ? join(FILES_DIR, 'node/lib') + ':' + join(TERMUX, 'lib')
      : join(FILES_DIR, 'node/lib'),
    GIT_CONFIG_NOSYSTEM: '1',
    GIT_CONFIG_GLOBAL: gitConfig,
    TMPDIR: join(FILES_DIR, 'tmp'),
    TMP: join(FILES_DIR, 'tmp'),
    TEMP: join(FILES_DIR, 'tmp'),
    TERM: 'xterm-256color',
    CI: '1',
    // pnpm 在非 TTY 下默认静默；append-only 是它专为管道日志设计的行式进度。
    // 通过 npm_config_* 传递，可穿透 dsh CLI 内部再起的 pnpm 子进程。
    npm_config_reporter: 'append-only',
    OPENSSL_CONF: '/dev/null',
    // Termux OpenSSL 4 不再自带 Mozilla 根证书；显式指向 termux 的 CA bundle。
    SSL_CERT_FILE: join(TERMUX, 'etc/tls/cert.pem'),
    PATH: pathParts.join(':'),
    ...extra,
  };
  if (termuxReady) {
    env.PREFIX = TERMUX;
    env.GIT_EXEC_PATH = join(TERMUX, 'libexec/git-core');
  }
  return env;
}

function dshCli() {
  return join(DSH_PREFIX, 'node_modules/@deepseek-ai/dsh/lib/bin.js');
}

function dshInstalled() {
  return existsSync(dshCli());
}

function ensurePnpm() {
  mkdirSync(TOOLS, { recursive: true });
  const pnpmRoot = join(FILES_DIR, '.tools', 'lib/node_modules/pnpm');
  const pnpmMjs = join(pnpmRoot, 'bin/pnpm.mjs');
  let pnpmCjs = join(pnpmRoot, 'bin/pnpm.cjs');

  // 旧版本把 shell wrapper 写到 TOOLS/bin/pnpm 时，会跟随 npm 生成的
  // 符号链接把 pnpm.mjs 覆盖成 shell 脚本。检测到这种破损就重装 pnpm。
  if (existsSync(pnpmMjs)) {
    const head = readFileSync(pnpmMjs, 'utf8').slice(0, 200);
    if (head.includes('exec "') || head.includes('#!/system/bin/sh') || head.includes('#!/bin/sh')) {
      log('pnpm.mjs corrupted, reinstalling pnpm@' + PNPM_VERSION + ' ...');
      rmSync(pnpmRoot, { recursive: true, force: true });
      for (const name of ['pnpm', 'pn', 'pnpx', 'pnx']) {
        rmSync(join(FILES_DIR, '.tools', 'bin', name), { recursive: true, force: true });
      }
      pnpmCjs = join(pnpmRoot, 'bin/pnpm.cjs');
    }
  }
  if (!existsSync(pnpmCjs)) pnpmCjs = join(FILES_DIR, '.tools', 'bin/pnpm.cjs');
  if (!existsSync(pnpmCjs)) {
    log('installing pnpm@' + PNPM_VERSION + ' ...');
    const r = run(NPM_BIN, [
      'install', '-g', `pnpm@${PNPM_VERSION}`, '--prefix', TOOLS,
      '--registry', REGISTRY, '--no-audit', '--no-fund', ...NPM_NET_ARGS,
    ], { env: envBase(), timeoutMs: NPM_TIMEOUT_MS });
    if (!r) {
      log('FATAL: pnpm install failed');
      process.exit(1);
    }
    pnpmCjs = join(pnpmRoot, 'bin/pnpm.cjs');
    if (!existsSync(pnpmCjs)) pnpmCjs = join(FILES_DIR, '.tools', 'bin/pnpm.cjs');
  }
  // dsh plugin 通过 PATH 里的 `pnpm` 命令转发；Android 没有 /usr/bin/env，
  // 所以写一个 system sh wrapper 保证 pnpm 可执行。
  // 注意：TOOLS/bin/pnpm 可能是 npm 生成的符号链接，必须先删掉再写文件，
  // 否则 writeFileSync 会跟着符号链接覆盖真正的 pnpm.mjs。
  const wrapper = join(FILES_DIR, '.tools', 'bin/pnpm');
  const wrapperBody = `#!/system/bin/sh\nexec "${NODE_BIN}" "${pnpmCjs}" "$@"\n`;
  try {
    if (existsSync(wrapper) && readFileSync(wrapper, 'utf8') === wrapperBody) {
      log('pnpm wrapper up-to-date: ' + wrapper);
      return pnpmCjs;
    }
  } catch {}
  rmSync(wrapper, { recursive: true, force: true });
  writeFileSync(wrapper, wrapperBody);
  try { chmodSync(wrapper, 0o755); } catch {}
  log('pnpm wrapper: ' + wrapper);
  return pnpmCjs;
}

function ensureHostPkg() {
  // 必须有 package.json：没有它 npm 视为临时安装，不生成 package-lock.json，
  // 导致每次安装都重新联网解析全部依赖 manifest（弱网下极易卡住）。
  const pkgFile = join(DSH_PREFIX, 'package.json');
  if (existsSync(pkgFile)) return;
  try {
    writeFileSync(pkgFile, JSON.stringify({
      name: 'dsh-host',
      private: true,
      version: '0.0.0',
    }, null, 2) + '\n');
    log('created ' + pkgFile + ' (enables lockfile + cache-friendly installs)');
  } catch (e) {
    log('WARN create host package.json: ' + e.message);
  }
}

function ensureDsh() {
  mkdirSync(DSH_PREFIX, { recursive: true });
  ensureHostPkg();
  // dsh 本体版本来自 dsh-runtime.json（DSH_TAG 仅用于显式回滚/升级）
  const tag = process.env.DSH_TAG || RUNTIME_SPEC.dshVersion;
  if (!tag) { log('FATAL: dsh-runtime.json missing dshVersion'); process.exit(1); }
  const pkgSpec = `@deepseek-ai/dsh@${tag}`;
  const pkgDir = join(DSH_PREFIX, 'node_modules/@deepseek-ai/dsh');
  const beforeVersion = (() => {
    try { return JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8')).version || ''; } catch { return ''; }
  })();
  const pnpmBin = join(FILES_DIR, '.tools', 'bin', 'pnpm');
  const pnpmStoreEnv = { npm_config_store_dir: join(FILES_DIR, '.tools', 'pnpm-store') };
  const pnpmCommon = ['--ignore-scripts', '--prefer-offline', '--reporter', 'append-only', '--loglevel', 'warn'];

  log(`install/update ${pkgSpec} ... (currently ${beforeVersion || 'absent'})`);
  // 引擎优先级：pnpm（内存占用远低于 npm；npm Arborist 在设备上解析 150+ 包
  // 依赖树会把 2GB 堆吃爆 OOM）→ 换官方源再试 pnpm → 最后才用 npm 兜底并调大堆。
  const attempts = [
    { label: 'pnpm/' + REGISTRY, cmd: pnpmBin, engine: 'pnpm', registry: REGISTRY, env: pnpmStoreEnv },
    { label: 'pnpm/' + REGISTRY_FALLBACK, cmd: pnpmBin, engine: 'pnpm', registry: REGISTRY_FALLBACK, env: pnpmStoreEnv },
    {
      label: 'npm/' + REGISTRY + '(heap-3g)',
      cmd: NPM_BIN,
      engine: 'npm',
      registry: REGISTRY,
      env: { NODE_OPTIONS: '--max-old-space-size=3072' },
    },
  ];
  let succeeded = false;
  for (const a of attempts) {
    const args = a.engine === 'pnpm'
      ? ['add', '--dir', DSH_PREFIX, pkgSpec, '--registry', a.registry, ...pnpmCommon]
      : ['install', '--prefix', DSH_PREFIX, pkgSpec, '--registry', a.registry,
        '--no-audit', '--no-fund', '--ignore-scripts', '--force', ...NPM_NET_ARGS];
    if (a !== attempts[0]) log(`retrying with engine ${a.label} ...`);
    let r = runEx(a.cmd, args, { env: { ...envBase(), ...a.env }, timeoutMs: NPM_TIMEOUT_MS });
    // P0 修复：npm 布局 → pnpm 需清空重建，但绝不在安装前预删——弱网下
    // "先删后装"一次失败就把可用安装毁成零安装。改为：pnpm 首次失败且
    // 检测到 npm 布局（无 pnpm-lock）时才清理，并就地重试一次。
    if ((!r.ok || !dshInstalled()) && a.engine === 'pnpm' && !a._migrated &&
        existsSync(join(DSH_PREFIX, 'node_modules')) &&
        !existsSync(join(DSH_PREFIX, 'pnpm-lock.yaml'))) {
      a._migrated = true;
      log('pnpm: npm-layout node_modules detected after failure, cleaning and retrying once');
      try { rmSync(join(DSH_PREFIX, 'node_modules'), { recursive: true, force: true }); }
      catch (e) { log('WARN clean node_modules: ' + e.message); }
      r = runEx(a.cmd, args, { env: { ...envBase(), ...a.env }, timeoutMs: NPM_TIMEOUT_MS });
    }
    if (isOom(r)) log(`OOM detected on ${a.label}, switching engine`);
    if (r.ok && dshInstalled()) {
      log('installed via ' + a.label);
      succeeded = true;
      break;
    }
    log(`attempt ${a.label} failed (ok=${r.ok}, dshInstalled=${dshInstalled()})`);
  }
  if (!succeeded || !dshInstalled()) {
    log('FATAL: official dsh install/update failed after all engines/registries');
    process.exit(1);
  }
  // 升级有效性校验：包管理器在已有依赖满足 spec（如 ^0.1.1-rc.2 对 latest
  // 解析出 0.1.2-rc.1 视为已满足）时会 exit=0 但什么都不装。这里对照
  // dist-tag 实际解析版本；未达 tag 则 remove 后强制重装一次。
  let afterVersion = beforeVersion;
  let distTagVersion = '';
  try {
    afterVersion = JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8')).version || '';
  } catch {}
  try {
    const regBody = runCapture(NODE_BIN, [
      '-e',
      `fetch((process.env.DSH_REG_URL||'')+'/@deepseek-ai/dsh').then(r=>r.json()).then(j=>{console.log(JSON.stringify(j['dist-tags']||{}))}).catch(()=>console.log('{}'))`,
    ], { env: { ...envBase(), DSH_REG_URL: REGISTRY }, timeoutMs: 60_000 });
    distTagVersion = String(JSON.parse(regBody || '{}')[tag] || '');
  } catch (e) {
    log('WARN dist-tag probe failed: ' + e.message);
  }
  const tagSatisfied = !distTagVersion || afterVersion === distTagVersion ||
    (typeof cmpVer === 'function' && cmpVer(afterVersion, distTagVersion) >= 0);
  if (!tagSatisfied) {
    log(`stale install detected: ${afterVersion} != dist-tag ${tag}=${distTagVersion}, force reinstall`);
    runEx(pnpmBin, ['remove', '--dir', DSH_PREFIX, '@deepseek-ai/dsh', ...pnpmCommon],
      { env: { ...envBase(), ...pnpmStoreEnv }, timeoutMs: NPM_TIMEOUT_MS });
    const fr = runEx(pnpmBin, ['add', '--dir', DSH_PREFIX, pkgSpec, '--registry', REGISTRY, ...pnpmCommon],
      { env: { ...envBase(), ...pnpmStoreEnv }, timeoutMs: NPM_TIMEOUT_MS });
    try {
      afterVersion = JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8')).version || afterVersion;
    } catch {}
    if (!fr.ok || afterVersion === beforeVersion) {
      log(`WARN forced reinstall still at ${afterVersion} (registry mirror may lag upstream)`);
    }
  }
  try {
    const lock = existsSync(join(DSH_PREFIX, 'pnpm-lock.yaml')) ? 'pnpm' : 'npm';
    log(`dsh version: ${afterVersion || 'unknown'} (lockfile=${lock}, dist-tag ${tag}=${distTagVersion || '?'})`);
  } catch {}
  // 钉死版本校验：DSH_TAG 为精确版本号时，装完必须精确等于该版本，
  // 否则说明镜像滞后/解析漂移——日志大声报出来，别让版本静默漂移。
  if (tag !== 'latest' && tag !== 'next' && afterVersion && afterVersion !== tag) {
    log(`WARN pinned version mismatch: installed ${afterVersion}, expected ${tag}`);
  }
}

/** runEx 的静默变体：不回显命令行、输出不进终端日志，返回 stdout。 */
function runCapture(cmd, args, opts = {}) {
  const r = spawnSync(cmd, args, { timeout: opts.timeoutMs ?? 60_000, encoding: 'utf8', env: opts.env || process.env });
  if (r.error) throw r.error;
  return r.stdout || '';
}

/**
 * Android 兼容：@vscode/ripgrep 没有 android-arm64 平台包，导致
 * dsh-tool-fs-search 的 glob/grep 工具报
 * “glob could not start its search command (ripgrep launch failed)”。
 * 优先使用内置 Termux 已通过 `pkg install -y ripgrep` 安装的原生 rg；
 * 只有 Termux rg 不存在时才安装 @vscode/ripgrep-linux-arm64（静态二进制，可在 Android 上运行），
 * 供 stub-dsh.mjs 把 @vscode/ripgrep 解析器指向它。
 * --force 是必要的：npm 在 process.platform=android 时会按 EBADPLATFORM 拒绝 linux 包。
 */
function ensureRipgrepFallback() {
  const rgPkg = join(DSH_PREFIX, 'node_modules/@vscode/ripgrep/package.json');
  if (!existsSync(rgPkg)) {
    log('@vscode/ripgrep not installed, skip ripgrep fallback');
    return;
  }
  const termuxRg = join(FILES_DIR, 'termux/usr/bin/rg');
  if (existsSync(termuxRg)) {
    log('Termux ripgrep already installed, skip npm fallback: ' + termuxRg);
    return;
  }
  let rgVersion = '1.18.0';
  try {
    rgVersion = JSON.parse(readFileSync(rgPkg, 'utf8')).version || rgVersion;
  } catch {}
  const fallbackDir = join(DSH_PREFIX, 'node_modules/@vscode/ripgrep-linux-arm64');
  const fallbackBin = join(fallbackDir, 'bin/rg');
  if (existsSync(fallbackBin)) {
    // 防止旧安装里 fallback 是 extraneous 包、下次 npm install 被 prune 掉。
    try {
      const pkgFile = join(DSH_PREFIX, 'package.json');
      const pkg = JSON.parse(readFileSync(pkgFile, 'utf8'));
      pkg.dependencies = pkg.dependencies || {};
      pkg.dependencies['@vscode/ripgrep-linux-arm64'] = pkg.dependencies['@vscode/ripgrep-linux-arm64'] || '^' + rgVersion;
      writeFileSync(pkgFile, JSON.stringify(pkg, null, 2) + '\n');
    } catch (e) {
      log('WARN declare ripgrep fallback: ' + e.message);
    }
    log('ripgrep linux-arm64 fallback already present: ' + fallbackBin);
    return;
  }
  log('installing ripgrep linux-arm64 fallback @' + rgVersion + ' ...');
  // 引擎跟随 dsh 主安装：pnpm 管理的目录绝不能再用 npm 写（会破坏 .pnpm 布局）
  const pnpmManaged = existsSync(join(DSH_PREFIX, 'pnpm-lock.yaml'));
  const pnpmBin = join(FILES_DIR, '.tools', 'bin', 'pnpm');
  const installFallback = (spec, registry) => {
    if (pnpmManaged) {
      return run(pnpmBin, ['add', '--dir', DSH_PREFIX, spec, '--registry', registry,
        '--ignore-scripts', '--prefer-offline', '--reporter', 'append-only', '--loglevel', 'warn'], {
        env: { ...envBase(), npm_config_store_dir: join(FILES_DIR, '.tools', 'pnpm-store') },
        timeoutMs: NPM_TIMEOUT_MS,
      });
    }
    return run(NPM_BIN, ['install', '--prefix', DSH_PREFIX, spec, '--registry', registry,
      '--no-audit', '--no-fund', '--ignore-scripts', '--force', ...NPM_NET_ARGS], {
      env: { ...envBase(), NODE_OPTIONS: '--max-old-space-size=3072' },
      timeoutMs: NPM_TIMEOUT_MS,
    });
  };
  let ok = installFallback(`@vscode/ripgrep-linux-arm64@${rgVersion}`, REGISTRY);
  if (!ok || !existsSync(fallbackBin)) {
    log('exact version fallback install failed, retrying latest on fallback registry ...');
    ok = installFallback('@vscode/ripgrep-linux-arm64', REGISTRY_FALLBACK);
  }
  if (!ok || !existsSync(fallbackBin)) {
    log('WARN: ripgrep linux-arm64 fallback install failed (glob/grep may fail on Android)');
  } else {
    log('ripgrep linux-arm64 fallback ready: ' + fallbackBin);
  }
}

/** 解析 ustar tar（无需外部工具）：文件/目录/符号链接；只提取指定前缀。 */
function untarWithPrefix(buf, dest, prefix) {
  let off = 0;
  let files = 0;
  const strip = prefix.replace(/\/+$/, '') + '/';
  while (off + 512 <= buf.length) {
    const h = buf.subarray(off, off + 512);
    if (h.every((b) => b === 0)) break;
    const name0 = h.subarray(0, 100).toString('utf8').replace(/\0[\s\S]*$/, '');
    if (!name0) break;
    const prefix0 = h.subarray(345, 500).toString('utf8').replace(/\0[\s\S]*$/, '');
    const rawName = (prefix0 ? prefix0 + '/' : '') + name0;
    const name = rawName.replace(/^\.\//, '');
    if (name.includes('..') || name.startsWith('/') || /^[A-Za-z]:/.test(name)) {
      off += 512 + Math.ceil(parseInt(h.subarray(124, 136).toString('utf8').replace(/\0[\s\S]*$/, '').trim(), 8) / 512) * 512;
      continue;
    }
    const size = parseInt(h.subarray(124, 136).toString('utf8').replace(/\0[\s\S]*$/, '').trim(), 8) || 0;
    const type = String.fromCharCode(h[156]);
    const data = buf.subarray(off + 512, off + 512 + size);
    // 只处理匹配前缀的条目；third_party 顶层目录本身也跳过
    const matched = !prefix
      ? (name !== '.' && name !== '')
      : (name === strip.slice(0, -1) || name.startsWith(strip));
    if (matched) {
      const rel = !prefix
        ? name
        : (name.startsWith(strip) ? name.slice(strip.length) : '');
      if (rel) {
        const p = join(dest, rel);
        if (type === '5') {
          mkdirSync(p, { recursive: true });
        } else if (type === '2') {
          const target = h.subarray(157, 257).toString('utf8').replace(/\0[\s\S]*$/, '');
          mkdirSync(dirname(p), { recursive: true });
          try { symlinkSync(target, p); } catch {}
        } else if (type === '0' || type === '\0') {
          mkdirSync(dirname(p), { recursive: true });
          writeFileSync(p, data);
          files++;
        }
      }
    }
    off += 512 + Math.ceil(size / 512) * 512;
  }
  log(`untar: ${files} files (prefix=${strip}) -> ${dest}`);
  return files;
}

/** 轻量内容指纹（fnv1a 32bit + 字节数）：本地 debug 重建 versionCode 不变时，
 *  也能感知资产内容变化。文件取长度+头 64KB；目录由调用方聚合。 */
function contentFingerprint(buf) {
  let h = 0x811c9dc5;
  const n = Math.min(buf.length, 64 * 1024);
  const step = Math.max(1, Math.floor(n / 4096)); // 最多采样 4KB 点
  for (let i = 0; i < n; i += step) {
    h ^= buf[i];
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h.toString(16) + '-' + buf.length;
}

function extractPlugins() {
  if (!PREBUILT || !existsSync(PREBUILT)) {
    log('DSH_PREBUILT not set or missing, skip bundled plugin extraction');
    return;
  }
  // 提取完成标记由脚本自己维护（不能由 prebuilt 拷贝侧维护）：APK 升级后
  // prebuilt 可能已覆盖为新包，但 plugins 目录还是旧包，必须在提取成功后
  // 才写标记；否则会误跳过新包的提取。
  // 标记格式：apk:<ver>/<指纹>——指纹覆盖同 versionCode 换包的场景（本地 debug 重建）。
  const extractedMarker = join(FILES_DIR, '.plugins-extracted-ok');
  const raw = readFileSync(PREBUILT);
  const buf = (raw[0] === 0x1f && raw[1] === 0x8b) ? gunzipSync(raw) : raw;
  const prebuiltFp = contentFingerprint(buf);
  let markerOk = false;
  if (DSH_APK_VER && existsSync(extractedMarker)) {
    try { markerOk = readFileSync(extractedMarker, 'utf8').trim() === 'apk:' + DSH_APK_VER + '/' + prebuiltFp; } catch {}
  }
  if (markerOk && BUILTIN_PLUGINS.every((d) => existsSync(join(PLUGINS_DIR, d, 'package.json')))) {
    log('bundled plugins already extracted for apk:' + DSH_APK_VER + '/' + prebuiltFp + ', skip untar');
    return;
  }
  try {
    mkdirSync(PLUGINS_DIR, { recursive: true });
    // 升级自旧包时清掉随包插件的旧文件（源码/测试/旧 sourcemap），
    // 避免精简归档后残留旧文档与废弃插件；node_modules 桥接和用户自装插件不动。
    // 只清仍在役的随包源以更新运行期文件；退役项交给 retireBuiltins 先注销 profile 再删除，
    // 不能在此提前删目录，否则注销失败时旧 profile 会指向已消失的插件。
    // 在役内置源先清旧文件再解包（避免合集精简后残留旧模块）；dsh-mobile-nav 是已退役项，
    // 不能在此提前删：留给 retireBuiltins 官方注销成功后再清目录。
    for (const stale of ['dsh-web-mobile', 'dsh-net-proxy']) {
      try { rmSync(join(PLUGINS_DIR, stale), { recursive: true, force: true }); } catch {}
    }
    let extractedFiles = untarWithPrefix(buf, PLUGINS_DIR, 'third_party');
    // 兼容直接打包 plugins.tgz（顶层就是插件目录而非 third_party/）：
    // 如果上面没解出任何东西且包内没有 third_party 前缀，再整体解到 plugins。
    const anyBuiltin = BUILTIN_PLUGINS.some((d) => existsSync(join(PLUGINS_DIR, d, 'package.json')));
    if (!anyBuiltin) {
      log('no third_party prefix found, try extracting archive to plugins dir directly');
      extractedFiles += untarWithPrefix(buf, PLUGINS_DIR, '');
    }
    const builtinReady = BUILTIN_PLUGINS.some((d) => existsSync(join(PLUGINS_DIR, d, 'package.json')));
    if (extractedFiles > 0 && builtinReady && DSH_APK_VER) {
      try { writeFileSync(extractedMarker, 'apk:' + DSH_APK_VER + '/' + prebuiltFp + '\n'); } catch {}
    }
  } catch (t) {
    log('WARN extract plugins failed: ' + t.message);
  }
}

function dshPlugin(args) {
  if (!dshInstalled()) {
    log('dsh not installed at ' + dshCli());
    return false;
  }
  return run(NODE_BIN, [dshCli(), 'plugin', '--profile', DSH_PROFILE, ...args], { env: envBase(), timeoutMs: PLUGIN_TIMEOUT_MS });
}

function pkgVersion(dir) {
  try { return JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).version || ''; } catch { return ''; }
}

/** profile package.json 的 dependencies（插件装配登记处：name -> link:路径）。 */
function profileDeps() {
  try {
    const pkg = JSON.parse(readFileSync(join(FILES_DIR, '.dsh/profiles', DSH_PROFILE, 'package.json'), 'utf8'));
    return pkg.dependencies || {};
  } catch { return {}; }
}

/**
 * 把 APK 内置的 extra-plugins 源同步到 plugins 目录：以「版本@APK版本」为签名，
 * 签名一致则跳过；APK 升级或插件版本变化（哪怕没 bump version）都整目录替换——
 * 修复旧逻辑「目标存在即永不更新」导致 APK 升级后内置插件停留在旧版本的问题。
 */
const EXTRA_SYNC_MARKER = join(FILES_DIR, '.extra-plugins-synced.json');
function readSyncMarker() {
  try { return JSON.parse(readFileSync(EXTRA_SYNC_MARKER, 'utf8')); } catch { return {}; }
}
/** 目录内容聚合指纹：递归每个文件取 fnv1a(相对路径+长度+头 64KB 采样) 后再聚合。
 *  覆盖「版本号没 bump 但内容变了」与同 versionCode 换包两种场景。 */
function dirFingerprint(dir) {
  let h = 0x811c9dc5;
  const update = (s) => {
    for (let i = 0; i < s.length; i++) {
      h ^= s.charCodeAt(i) & 0xff;
      h = Math.imul(h, 0x01000193) >>> 0;
    }
  };
  const walk = (d, rel) => {
    let ents;
    try { ents = readdirSync(d, { withFileTypes: true }); } catch { return; }
    for (const e of ents.sort((a, b) => a.name < b.name ? -1 : 1)) {
      const r = rel ? rel + '/' + e.name : e.name;
      if (e.isDirectory()) { walk(join(d, e.name), r); continue; }
      if (!e.isFile()) continue;
      try {
        const buf = readFileSync(join(d, e.name));
        update(r + ':' + contentFingerprint(buf));
      } catch {}
    }
  };
  walk(dir, '');
  return h.toString(16);
}

function syncExtraPlugin(dir, dest) {
  const src = join(EXTRA_PLUGINS_SRC, dir);
  if (!existsSync(join(src, 'package.json'))) return false;
  const srcVer = pkgVersion(src);
  const sig = srcVer + '@apk:' + (DSH_APK_VER || '0') + '/' + dirFingerprint(src);
  const markers = readSyncMarker();
  if (markers[dir] === sig && existsSync(join(dest, 'package.json'))) return false;
  const dstVer = pkgVersion(dest);
  try {
    rmSync(dest, { recursive: true, force: true });
    cpSync(src, dest, { recursive: true, force: true });
    markers[dir] = sig;
    try { writeFileSync(EXTRA_SYNC_MARKER, JSON.stringify(markers)); } catch {}
    log(`extra plugin ${dir} synced: ${dstVer || 'absent'} -> ${srcVer} (apk ${DSH_APK_VER || '0'})`);
    return true;
  } catch (e) {
    log(`WARN sync extra plugin ${dir}: ${e.message}`);
    return false;
  }
}

function addLocalPlugin(dir) {
  const p = join(PLUGINS_DIR, dir);
  // 1) APK 内置源同步（版本变化才覆盖）
  syncExtraPlugin(dir, p);
  if (!existsSync(join(p, 'package.json'))) {
    log(`skip builtin plugin ${dir}: not bundled`);
    return false;
  }
  // 2) 幂等跳过：profile 已按 link: 登记同一路径 → 无需再跑 dsh plugin add
  //    （每次安装 9 个插件逐个起 CLI 很慢；profile 重置后登记消失会自动重装）
  const link = 'link:' + p;
  const deps = profileDeps();
  if (Object.values(deps).some((v) => v === link)) {
    log(`plugin ${dir} already wired, skip add`);
    return true;
  }
  log(`dsh plugin add ${dir}`);
  return dshPlugin(['add', p]);
}

/** 路由预设不是 pnpm bundle，需整体拷贝/展平到 .agent-presets（特殊适配）。 */
function copyPresets() {
  const srcRoot = join(PLUGINS_DIR, 'router-preset');
  if (!existsSync(srcRoot)) {
    log('router-preset not bundled, skip preset copy');
    return;
  }
  const destRoot = join(FILES_DIR, '.dsh/.agent-presets');
  mkdirSync(destRoot, { recursive: true });
  try {
    const sourceNames = new Set();
    if (existsSync(join(srcRoot, 'agent.cordis.yml'))) {
      const dest = join(destRoot, 'router-preset');
      rmSync(dest, { recursive: true, force: true });
      cpSync(srcRoot, dest, { recursive: true, force: true });
      log('preset installed: router-preset');
    } else {
      let copied = 0;
      for (const child of readdirSync(srcRoot, { withFileTypes: true })) {
        if (!child.isDirectory()) continue;
        sourceNames.add(child.name);
        const childSrc = join(srcRoot, child.name);
        if (!existsSync(join(childSrc, 'agent.cordis.yml'))) continue;
        const dest = join(destRoot, child.name);
        rmSync(dest, { recursive: true, force: true });
        cpSync(childSrc, dest, { recursive: true, force: true });
        copied++;
      }
      const legacy = join(destRoot, 'router-preset');
      if (existsSync(legacy) && !existsSync(join(legacy, 'agent.cordis.yml'))) {
        rmSync(legacy, { recursive: true, force: true });
      }
      log('preset install: router-preset (' + copied + ' subpresets)');
    }
    // 上游当前不再发布 router-pro；
    // 清理历史安装残留，避免 agent-presets 里出现已移除的预设。
    for (const stale of ['router-pro']) {
      if (!sourceNames.has(stale)) {
        rmSync(join(destRoot, stale), { recursive: true, force: true });
        log('removed stale preset: ' + stale + ' (upstream reverted to v0.2.0)');
      }
    }
  } catch (e) {
    log('WARN preset copy failed: ' + e.message);
  }
}

/** 仅认领指向本应用 files/plugins/<退役目录> 的 link: 依赖，绝不越权移除用户自装插件。 */
function isOwnPluginLink(value, ownDir) {
  if (typeof value !== 'string' || !value.startsWith('link:')) return false;
  return normalize(value.slice(5)) === normalize(ownDir);
}

function retireBuiltins() {
  let ok = 0, fail = 0;
  for (const r of RETIRED_BUILTINS) {
    const ownDir = join(PLUGINS_DIR, r.dir);
    let pkgName = '';
    try { pkgName = JSON.parse(readFileSync(join(ownDir, 'package.json'), 'utf8')).name || ''; } catch {}
    const deps = profileDeps();
    const ownedKeys = Object.entries(deps)
      .filter(([, v]) => isOwnPluginLink(v, ownDir))
      .map(([k]) => k);
    const foreign = Object.entries(deps).filter(([k, v]) => (r.names.includes(k) || isOwnPluginLink(v, ownDir)) && !isOwnPluginLink(v, ownDir));
    if (foreign.length) {
      log(`retired builtin ${r.dir}: preserved user-installed dependency ${foreign.map(([k]) => k).join(', ')}`);
    }
    let removedAll = true;
    for (const key of ownedKeys) {
      log(`retiring builtin ${key} from profile (link -> ${ownDir})`);
      const removed = dshPlugin(['remove', key]);
      const still = Object.prototype.hasOwnProperty.call(profileDeps(), key);
      if (!removed || still) {
        removedAll = false;
        fail++;
        log(`ERROR retire ${key}: official plugin remove failed or dependency remains; keep files for safe retry`);
      } else {
        log(`retired builtin ${key}: dependency removed`);
        ok++;
      }
    }
    if (existsSync(ownDir)) {
      const ownedDir = !foreign.length && (pkgName === '' || r.names.includes(pkgName));
      if (removedAll && ownedDir) {
        try { rmSync(ownDir, { recursive: true, force: true }); log(`retired builtin ${r.dir}: removed bundled files`); }
        catch (e) { fail++; log(`WARN retire ${r.dir}: files remain: ${e.message}`); }
      } else if (!removedAll) {
        log(`retired builtin ${r.dir}: kept directory because profile still references it`);
      } else {
        log(`retired builtin ${r.dir}: kept directory (not owned bundled copy)`);
      }
    }
  }
  return { ok, fail };
}

function installBuiltins() {
  let ok = 0, fail = 0;
  const retired = retireBuiltins();
  // 旧版特殊通道由插件管理页把该脚本复制到 files/ 根目录执行；通道退役后顺手清掉旧副本。
  // 不删除 files/routing-suite 数据目录或用户自行安装的扩展包，避免越过清理边界。
  const legacyRoutingHelper = join(FILES_DIR, 'routing-suite.mjs');
  if (existsSync(legacyRoutingHelper)) {
    try { rmSync(legacyRoutingHelper, { force: true }); log('retired routing-suite helper: removed legacy copied script'); }
    catch (e) { log('WARN remove legacy routing-suite helper: ' + e.message); }
  }
  for (const d of BUILTIN_PLUGINS) {
    if (addLocalPlugin(d)) ok++; else fail++;
  }
  log(`retired plugins cleaned: ${retired.ok} removed, ${retired.fail} failed`);
  log(`builtin plugins assembled: ${ok} ok, ${fail} failed / ${BUILTIN_PLUGINS.length} total`);
  copyPresets();
  cleanBuiltinPatch();
}

/**
 * 内置插件以 link: 方式装配在 files/plugins 下，包管理器不会把依赖安装到该目录。
 * 这里把 dsh-prefix 的依赖桥接（符号链接）到 plugins/node_modules，使插件代码
 * 从 files/plugins/* 加载时也能解析 @deepseek-ai/* 等运行时依赖。
 * npm 扁平布局：桥接 node_modules 顶层即可。
 * pnpm 布局：顶层只有直接依赖，传递依赖在 .pnpm 虚拟store 里——额外扫描 store，
 * 把每个唯一包名（作用域包、多版本取最高）也桥接进去，恢复扁平解析语义。
 */
function cmpVer(a, b) {
  // 语义化版本比较，与 Kotlin 侧 DshUpdater.compareVersions 保持一致：
  // ① core 逐段数字比较；② prerelease 低于正式版；③ prerelease 逐段比较，
  //    纯数字段按数值比（"rc.10" > "rc.6"），非数字段按字典序，数字段 < 非数字段；
  // ④ prerelease 段数多者更高（1.0.0-rc.1.1 > 1.0.0-rc.1）。
  const parse = (v) => {
    const noBuild = String(v).trim().split('+')[0];
    const dash = noBuild.indexOf('-');
    const coreStr = dash === -1 ? noBuild : noBuild.slice(0, dash);
    const preStr = dash === -1 ? '' : noBuild.slice(dash + 1);
    const core = coreStr.split('.').map((n) => parseInt(n, 10) || 0);
    const pre = preStr ? preStr.split('.') : null;
    return { core, pre };
  };
  const pa = parse(a);
  const pb = parse(b);
  for (let i = 0; i < 3; i++) {
    const d = (pa.core[i] || 0) - (pb.core[i] || 0);
    if (d) return d;
  }
  if (!pa.pre && !pb.pre) return 0;
  if (!pa.pre) return 1;
  if (!pb.pre) return -1;
  const len = Math.min(pa.pre.length, pb.pre.length);
  for (let i = 0; i < len; i++) {
    const x = pa.pre[i];
    const y = pb.pre[i];
    const xn = /^\d+$/.test(x) ? parseInt(x, 10) : null;
    const yn = /^\d+$/.test(y) ? parseInt(y, 10) : null;
    let cmp;
    if (xn !== null && yn !== null) cmp = xn - yn;
    else if (xn !== null) cmp = -1; // 数字段 < 非数字段（semver 规则）
    else if (yn !== null) cmp = 1;
    else cmp = x < y ? -1 : x > y ? 1 : 0;
    if (cmp) return cmp;
  }
  return pa.pre.length - pb.pre.length;
}

function linkPluginDeps() {
  const src = join(DSH_PREFIX, 'node_modules');
  const dest = join(PLUGINS_DIR, 'node_modules');
  if (!existsSync(src)) {
    log('WARN dsh-prefix node_modules missing, skip plugin dep bridge');
    return;
  }
  try {
    mkdirSync(dest, { recursive: true });
    let kept = 0;
    let linked = 0;
    let removed = 0;
    let warns = 0;
    const keep = new Set();
    const ensureLink = (name, target) => {
      if (keep.has(name)) return true;
      keep.add(name);
      if (name.includes('/')) {
        const scope = name.slice(0, name.indexOf('/'));
        keep.add(scope);
        mkdirSync(join(dest, scope), { recursive: true });
      }
      const link = join(dest, ...name.split('/'));
      try { if (readlinkSync(link) === target) { kept++; return true; } } catch {}
      rmSync(link, { recursive: true, force: true });
      try {
        symlinkSync(target, link);
        linked++;
        return true;
      } catch (e) {
        warns++;
        log('WARN bridge plugin dep ' + name + ': ' + e.message);
        return false;
      }
    };
    // 1) 直接依赖（两种布局都存在）
    for (const ent of readdirSync(src, { withFileTypes: true })) {
      if (ent.name.startsWith('.')) continue;
      ensureLink(ent.name, join(src, ent.name));
    }
    // 2) pnpm 传递依赖：扫描 .pnpm/<pkg>@<ver>_peerhash/node_modules/*
    const store = join(src, '.pnpm');
    if (existsSync(store)) {
      const best = new Map(); // name -> {dir, ver}
      for (const d of readdirSync(store)) {
        if (d.startsWith('.')) continue;
        const nm = join(store, d, 'node_modules');
        if (!existsSync(nm)) continue;
        const found = [];
        try {
          for (const c of readdirSync(nm)) {
            if (c.startsWith('.')) continue;
            if (c.startsWith('@')) {
              for (const g of readdirSync(join(nm, c))) found.push([c + '/' + g, join(nm, c, g)]);
            } else {
              found.push([c, join(nm, c)]);
            }
          }
        } catch {}
        for (const [name, dir] of found) {
          let ver = '0.0.0';
          try { ver = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).version || ver; } catch {}
          const cur = best.get(name);
          if (!cur || cmpVer(ver, cur.ver) > 0) best.set(name, { dir, ver });
        }
      }
      let bridgedTransitive = 0;
      for (const [name, info] of best) {
        if (keep.has(name)) continue; // 直接依赖已从顶层桥接
        if (ensureLink(name, info.dir)) bridgedTransitive++;
      }
      log(`pnpm store bridge: ${best.size} unique packages, ${bridgedTransitive} transitive bridged`);
    }
    // 清理本轮未覆盖的旧链接（含历史遗留的孤立作用域目录）
    for (const ent of readdirSync(dest, { withFileTypes: true })) {
      if (!keep.has(ent.name)) {
        rmSync(join(dest, ent.name), { recursive: true, force: true });
        removed++;
      }
    }
    log(`plugin dep bridge: ${kept} kept, ${linked} linked, ${removed} stale removed, ${warns} warn -> ${dest}`);
  } catch (e) {
    log('WARN linkPluginDeps: ' + e.message);
  }
}

/** 清理旧版遗留的 profile patch 内置插件 insert，避免与 dsh.profile.bundles 重复装配。 */
function cleanBuiltinPatch() {
  const patch = join(FILES_DIR, '.dsh/profiles', DSH_PROFILE, 'cordis.patch.yml');
  if (!existsSync(patch)) return;
  try {
    const lines = readFileSync(patch, 'utf8').split(/\r?\n/);
    let out = [];
    let block = null;
    let keep = true;
    const flush = () => {
      if (block && keep) out.push(...block);
      block = null;
      keep = true;
    };
    for (const line of lines) {
      if (/^\s*- insert:\s*$/.test(line)) {
        flush();
        block = [line];
        keep = true;
      } else if (block) {
        const idMatch = line.match(/^\s*- id:\s*(\S+)\s*$/);
        const nameMatch = line.match(/^\s*name:\s*['"]?([^'"]+)['"]?\s*$/);
        // 同时清在役与退役 id：旧版安装可能还留着待清理的 insert。
        if (idMatch && (BUILTIN_IDS.has(idMatch[1]) || RETIRED_IDS.has(idMatch[1]))) keep = false;
        const patchName = nameMatch ? nameMatch[1].trim() : '';
        if (patchName && (BUILTIN_NAMES.has(patchName) || RETIRED_NAMES.has(patchName))) keep = false;
        block.push(line);
      } else {
        out.push(line);
      }
    }
    flush();
    // 旧实现把 "[]" 拼到已有用户 patch 末尾，产出非法的 "- id: ...\n[]" YAML。
    // 自愈：已有顶层列表项时移除游离的空流序列标记（顶层 sequence 不能与 [] 共存）。
    const hasEntries = out.some((l) => /^-\s/.test(l));
    if (hasEntries) out = out.filter((l) => l.trim() !== '[]');
    const cleaned = out.join('\n').replace(/\n{3,}/g, '\n\n').trim();
    const meaningful = out.filter((l) => l.trim() !== '' && !l.trim().startsWith('#'));
    if (meaningful.length === 0) {
      writeFileSync(patch, (cleaned ? cleaned + '\n' : '') + '[]\n');
    } else {
      writeFileSync(patch, cleaned + '\n');
    }
    log('builtin patch entries cleaned (profile patch dedupe)');
  } catch (e) {
    log('WARN cleanBuiltinPatch: ' + e.message);
  }
}

// ── Node engines guard ─────────────────────────────
// 只接受 npm 风格的 || / 比较符 / caret；DSH 的 engines.node 是先决条件，不能装到一半才发现。
function nodeVersionSatisfies(version, range) {
  const core = (v) => String(v || '').trim().replace(/^v/, '').split('-')[0].split('.').map((x) => parseInt(x, 10) || 0);
  const v = core(version);
  if (v[0] <= 0 && !core(range.replace(/^[^0-9]*/, ''))[0]) return false;
  return String(range || '').split('||').some((part) => part.trim().split(/\s+/).filter(Boolean).every((tok) => {
    const m = tok.match(/^(\^|>=|<=|>|<)?v?(\d+)(?:\.(\d+))?(?:\.(\d+))?/);
    if (!m) return false;
    const op = m[1] || '=';
    const b = [Number(m[2]), Number(m[3] || 0), Number(m[4] || 0)];
    const c = (a, b2) => { for (let i = 0; i < 3; i++) { if (a[i] !== b2[i]) return a[i] - b2[i]; } return 0; };
    if (op === '^') {
      if (c(v, b) < 0) return false;
      const upper = b[0] > 0 ? [b[0] + 1, 0, 0] : [0, b[1] + 1, 0];
      return c(v, upper) < 0;
    }
    const d = c(v, b);
    return op === '>=' ? d >= 0 : op === '>' ? d > 0 : op === '<=' ? d <= 0 : op === '<' ? d < 0 : d === 0;
  }));
}
function assertNodeEngine() {
  const range = RUNTIME_SPEC.nodeEngine || '^24.22.3 || >=26.13.1';
  let actual = '';
  try { actual = runCapture(NODE_BIN, ['--version'], { timeoutMs: 15000 }).trim(); } catch (e) { log('FATAL: 无法执行内置 Node（' + NODE_BIN + '）：' + e.message); process.exit(1); }
  if (!nodeVersionSatisfies(actual, range)) {
    log('FATAL: 内置 Node ' + actual + ' 不满足 DSH 引擎要求 ' + range + '；请安装包含新版运行时的启动器 APK');
    process.exit(1);
  }
  log('node engine ok: ' + actual + ' (' + range + ')');
}

// ── main ─────────────────────────────────────────────
log('=== official dsh install start ===');
log('HOME=' + HOME + ' DSH_PREFIX=' + DSH_PREFIX + ' PROFILE=' + DSH_PROFILE);
try { mkdirSync(join(FILES_DIR, 'tmp'), { recursive: true }); } catch {}

const pluginsOnly = process.argv.includes('--plugins-only');

assertNodeEngine();
ensurePnpm();
if (!pluginsOnly) {
  ensureDsh();
  ensureRipgrepFallback();
} else if (!dshInstalled()) {
  log('FATAL: --plugins-only but dsh not installed yet');
  process.exit(1);
} else {
  ensureRipgrepFallback();
}

extractPlugins();
installBuiltins();
linkPluginDeps();

try {
  writeFileSync(join(DSH_PREFIX, 'dsh-installed.json'), JSON.stringify({
    installedAt: new Date().toISOString(),
    profile: DSH_PROFILE,
    plugins: BUILTIN_PLUGINS,
  }, null, 2));
} catch (e) { log('WARN state file: ' + e.message); }

log('=== official dsh install done ===');
