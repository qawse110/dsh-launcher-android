package com.dsh.launcher.core

/** DSH 官方前端已有 manifest/192/512 图标；启动器 HTTPS 入口只需补网络直通 Service Worker 与注册脚本。 */
object DshRemotePwaAssets {
    const val SW_PATH = "/dsh-pwa-sw.js"
    const val REGISTER_PATH = "/dsh-pwa-register.js"
    const val INJECT_TAG = "<script src=\"$REGISTER_PATH\" defer></script>"
    const val RESUME_JS_PATH = DshPwaLaunchBridge.RESUME_JS_PATH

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
  if (url.pathname.indexOf('/api/') === 0 || url.pathname === '/connect') return;
  event.respondWith(fetch(req));
});
""".trimIndent().toByteArray(Charsets.UTF_8)

    val registerJs: ByteArray = """
(function () {
  if (!('serviceWorker' in navigator)) return;
  navigator.serviceWorker.register('$SW_PATH', { scope: '/' }).catch(function () {});
})();
""".trimIndent().toByteArray(Charsets.UTF_8)

    fun httpsResources(): Map<String, RemotePwaResource> = mapOf(
        SW_PATH to RemotePwaResource("text/javascript; charset=utf-8", serviceWorkerJs, extraHeaders = "Service-Worker-Allowed: /\r\n"),
        REGISTER_PATH to RemotePwaResource("text/javascript; charset=utf-8", registerJs),
        RESUME_JS_PATH to RemotePwaResource("text/javascript; charset=utf-8", DshPwaLaunchBridge.resumeJs),
    )
}
