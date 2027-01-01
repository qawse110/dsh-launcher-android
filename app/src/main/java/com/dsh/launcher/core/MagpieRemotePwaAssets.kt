package com.dsh.launcher.core

/** 远程 PWA 的静态安装元数据与网络直通 Service Worker；不含凭据、不缓存 Magpie 内容。 */
object MagpieRemotePwaAssets {
    const val MANIFEST_PATH = "/manifest.json"
    const val SW_PATH = "/magpie-pwa-sw.js"
    const val REGISTER_PATH = "/magpie-pwa-register.js"
    const val CA_CERT_PATH = "/magpie-ca.crt"
    const val CA_PEM_PATH = "/magpie-ca.pem"
    const val BOOTSTRAP_PORT = 3092
    const val ICON_180_PATH = "/magpie-pwa-icon-180.png"
    const val ICON_192_PATH = "/magpie-pwa-icon-192.png"
    const val ICON_512_PATH = "/magpie-pwa-icon-512.png"

    val manifestJson: ByteArray = """
{
  "id": "/",
  "name": "Magpie 远程",
  "short_name": "Magpie",
  "description": "通过 Tailscale 远程使用 Magpie",
  "lang": "zh-CN",
  "start_url": "/",
  "scope": "/",
  "display": "standalone",
  "orientation": "any",
  "background_color": "#f4f4f6",
  "theme_color": "#f4f4f6",
  "icons": [
    { "src": "/magpie-pwa-icon-192.png", "sizes": "192x192", "type": "image/png", "purpose": "any" },
    { "src": "/magpie-pwa-icon-512.png", "sizes": "512x512", "type": "image/png", "purpose": "any" },
    { "src": "/magpie-pwa-icon-180.png", "sizes": "180x180", "type": "image/png", "purpose": "any" }
  ]
}
""".trimIndent().toByteArray(Charsets.UTF_8)

    /** 只做同源 GET 的网络直通，不缓存响应/登录内容；导航和 Range 请求不拦截以保留下载与流式行为。 */
    val serviceWorkerJs: ByteArray = """
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (event) {
  event.waitUntil(self.clients.claim());
});
self.addEventListener('fetch', function (event) {
  var req = event.request;
  if (req.method !== 'GET') return;
  if (req.mode === 'navigate' || req.headers.has('range')) return;
  var url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  if (url.pathname.indexOf('/api/') === 0) return;
  event.respondWith(fetch(req));
});
""".trimIndent().toByteArray(Charsets.UTF_8)

    val registerJs: ByteArray = """
(function () {
  if (!('serviceWorker' in navigator)) return;
  navigator.serviceWorker.register('$SW_PATH', { scope: '/' }).catch(function () {});
})();
""".trimIndent().toByteArray(Charsets.UTF_8)

    const val INJECT_TAG = "<script src=\"$REGISTER_PATH\" defer></script>"

    fun bootstrapHtml(ip: String, caFingerprint: String): String =
        "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
        "<title>Magpie 远程根证书</title><style>body{font-family:system-ui,sans-serif;max-width:42rem;margin:2rem auto;padding:0 1rem;line-height:1.65;color:#202124}code{word-break:break-all;background:#f1f3f4;padding:.15rem .35rem;border-radius:4px}a.btn{display:inline-block;background:#1a73e8;color:white;padding:.7rem 1.1rem;border-radius:8px;text-decoration:none;margin:.35rem .5rem .35rem 0}small{color:#5f6368}</style></head><body>" +
        "<h1>Magpie 远程 · 首次设置</h1><p>此页面只通过 Tailscale 提供本机的公开根证书与安装指引，不需要 Magpie 密钥。安装根证书后，再打开手机启动器中复制的 HTTPS 远程链接；浏览器会将该 Web 应用作为可安装应用提供。</p>" +
        "<p><a class=\"btn\" href=\"$CA_CERT_PATH\">下载根证书（Android / Windows）</a><a class=\"btn\" href=\"$CA_PEM_PATH\">下载 PEM（桌面手动导入）</a></p>" +
        "<h2>安装步骤</h2><ol><li><strong>Android Chrome：</strong>下载 <code>magpie-ca.crt</code>，打开系统下载内容并安装为 CA 证书；然后完全关闭并重新打开 Chrome，访问启动器复制的 HTTPS 链接，再选择「安装应用」。</li><li><strong>Windows：</strong>用 <code>certutil -user -addstore Root magpie-ca.crt</code> 将证书加入当前用户受信任根，重启浏览器后打开 HTTPS 链接，在地址栏安装应用。</li><li><strong>iOS / macOS：</strong>导入下载的证书，iOS 还需在「设置 → 通用 → 关于本机 → 证书信任设置」启用完全信任；macOS 导入后设为始终信任。</li><li>只安装给信任这台手机的用户；不需要时可在客户端系统中移除该根证书。</li></ol>" +
        "<p><strong>SHA-256 指纹：</strong><br><code>$caFingerprint</code></p>" +
        "<p><strong>下一步：</strong>回到手机「设置 → Magpie 远程访问」，点「复制 Magpie 远程链接」，在已信任根证书的远程设备打开该 HTTPS 链接；登录 Cookie 会持久保存，安装后的应用从根路径启动。</p>" +
        "<small>根私钥由 Magpie 所在手机生成并以 AndroidKeyStore 加密保存，不通过网络提供，也不会被远程客户端获得。客户端信任此根 CA 期间，应仅将这台手机视为可信管理设备。</small></body></html>"

    fun bootstrapHtmlBytes(ip: String, caFingerprint: String) = bootstrapHtml(ip, caFingerprint).toByteArray(Charsets.UTF_8)
}
