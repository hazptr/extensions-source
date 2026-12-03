package keiyoushi.lib.webviewpatch

import keiyoushi.utils.WebViewScope
import keiyoushi.utils.applicationContext

/**
 * Stops WebView from sending the `X-Requested-With` header, which it adds to every request it doesn't hand
 * `interceptRequest` (all POSTs among them) and which some Cloudflare sites refuse. WebView exposes no switch
 * for it, so the Keiyoushi Runtime adjusts the per-request adder in the app's own copy-on-write copy of the
 * WebView library; the request still leaves on WebView's own stack, so the fingerprint stays native Chrome.
 * The effect is process-wide and lasts the app's run.
 *
 * Call it inside a `runWebView` `configure` block **before the first** `loadUrl`/`loadData`. It returns only
 * once the patch has applied and passed its self-test, so the run's very first request already goes out
 * without the header. Any outcome other than success throws before a page loads — the header is never let out
 * as a fallback.
 *
 * Equivalent to `webViewPatches(context) { stripRequestedWith() }.await()`; see [webViewPatches] for a source
 * that opens its own WebView outside a `runWebView` block, and for applying several patches at once.
 *
 * Add `implementation(project(":lib:webviewpatch"))`.
 * Requires the Keiyoushi Runtime extension to be installed; otherwise it throws the install prompt.
 */
suspend fun WebViewScope<*>.stripRequestedWithHeader() {
    webViewPatches(applicationContext) { stripRequestedWith() }.await()
}
