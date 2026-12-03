package keiyoushi.lib.webviewpatch

import android.content.Context
import android.os.Bundle
import keiyoushi.lib.runtime.RuntimeUnavailableException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.io.IOException

internal const val REQUESTED_WITH = "requested-with"
internal const val NATIVE_WEB_APIS = "native-web-apis"

// The lowest catalog version of each patch this lib needs. Raise one when this lib comes to rely on a change
// a newer runtime makes to that patch; an older runtime then reports NeedsRuntimeUpdate for it.
private const val REQUESTED_WITH_VERSION = 1
private const val NATIVE_WEB_APIS_VERSION = 1

/**
 * The outcome of one patch of a [webViewPatches] set.
 */
sealed interface WebViewPatchOutcome {
    /** The patch is live for every WebView the source opens after [WebViewPatchSet.await] returns. */
    object Applied : WebViewPatchOutcome

    /**
     * The patch is live, but only for WebView renderers launched after the call; one already running keeps the
     * stock behaviour. A required patch treats this as not applied (its [WebViewPatchSet.await] throws), since a
     * WebView that reuses a running renderer would not carry it.
     */
    object AppliedFromNextRenderer : WebViewPatchOutcome

    /** This device or WebView build isn't covered; [reason] names it. The patch did nothing. */
    data class Unsupported(val reason: String) : WebViewPatchOutcome

    /** The installed Keiyoushi Runtime doesn't have this patch, or serves it below the version this lib needs. */
    object NeedsRuntimeUpdate : WebViewPatchOutcome
}

/** How a patch was requested: the lowest catalog version it needs, and whether a failure throws. */
internal data class PatchSpec(val minVersion: Int, val required: Boolean)

/**
 * Declares the WebView compatibility patches a source wants, in the order it wants them applied. Each method
 * adds one patch; a repeated method replaces its earlier entry.
 */
class WebViewPatchBuilder internal constructor() {
    internal val requests = LinkedHashMap<String, PatchSpec>()

    /** Stops WebView adding the `X-Requested-With` header. Required: [WebViewPatchSet.await] throws if it can't apply. */
    fun stripRequestedWith() {
        requests[REQUESTED_WITH] = PatchSpec(REQUESTED_WITH_VERSION, required = true)
    }

    /**
     * Turns WebView's switched-off Blink web APIs (Notifications, WebBluetooth, WebXR and others) back on with
     * their native implementations. Best-effort: [WebViewPatchSet.await] never throws for it, and leaves the APIs
     * absent (stock WebView) when it can't apply.
     */
    fun nativeWebApis() {
        requests[NATIVE_WEB_APIS] = PatchSpec(NATIVE_WEB_APIS_VERSION, required = false)
    }
}

/**
 * A declared set of WebView patches, not yet applied. [await] applies them through the Keiyoushi Runtime.
 */
class WebViewPatchSet internal constructor(
    private val context: Context,
    private val requests: Map<String, PatchSpec>,
) {
    /**
     * Applies the patches and returns each one's [WebViewPatchOutcome], keyed by its catalog id. Await it from a
     * source's init, before the source opens any WebView: a patch reaches only renderers launched after the call.
     *
     * Throws for a required patch (one added by [WebViewPatchBuilder.stripRequestedWith]) that could not be made
     * live — an [IOException] on an uncovered device or WebView build, or the runtime install/update prompt when
     * the runtime is missing or too old. An optional patch never throws; its outcome is reported instead.
     */
    @Throws(IOException::class)
    suspend fun await(): Map<String, WebViewPatchOutcome> = applyPatches(context, requests)
}

/**
 * Declares a set of WebView compatibility patches to apply through the Keiyoushi Runtime, for example
 * `webViewPatches(context) { stripRequestedWith(); nativeWebApis() }.await()`. Call [WebViewPatchSet.await] on
 * the result from a source's init, before the source opens any WebView.
 *
 * Add `implementation(project(":lib:webviewpatch"))`.
 */
fun webViewPatches(context: Context, declare: WebViewPatchBuilder.() -> Unit): WebViewPatchSet = WebViewPatchSet(context.applicationContext, WebViewPatchBuilder().apply(declare).requests)

private suspend fun applyPatches(context: Context, requests: Map<String, PatchSpec>): Map<String, WebViewPatchOutcome> {
    val runJob = currentCoroutineContext()[Job]
    val response = try {
        RuntimeModules.webviewpatch.bind<WebViewPatches>()
            .applyAll(buildRequest(requests), context, runJob)
    } catch (e: RuntimeUnavailableException) {
        // Runtime missing or too old to serve the batch contract: a required patch fails loudly, the rest no-op.
        if (requests.any { it.value.required }) throw e
        return requests.keys.associateWith { WebViewPatchOutcome.NeedsRuntimeUpdate }
    }
    val results = parseResponse(response)
    return requests.mapValues { (id, spec) ->
        // A missing id means the runtime didn't serve it (an older contract): treat as needing an update.
        val outcome = results[id]?.let(::responseToOutcome) ?: WebViewPatchOutcome.NeedsRuntimeUpdate
        outcome.also { if (spec.required) it.orThrow(id) }
    }
}

/** One patch's [WebViewPatches.applyAll] result as plain Kotlin fields, read out of the response [Bundle]. */
internal data class WebViewPatchResult(val state: String, val scope: String?, val detail: String?)

// Builds the applyAll request Bundle: the schema, and a nested bundle per id carrying its minimum version.
private fun buildRequest(requests: Map<String, PatchSpec>): Bundle = Bundle().apply {
    putInt(WebViewPatches.KEY_SCHEMA, WebViewPatches.SCHEMA)
    for ((id, spec) in requests) {
        putBundle(id, Bundle().apply { putInt(WebViewPatches.KEY_MIN_VERSION, spec.minVersion) })
    }
}

// Reads the response Bundle into plain per-id results. Ignores the schema key and any non-bundle entry, so an
// unexpected shape yields fewer results (mapped to NeedsRuntimeUpdate below), never a throw.
private fun parseResponse(response: Bundle): Map<String, WebViewPatchResult> {
    val out = LinkedHashMap<String, WebViewPatchResult>()
    for (key in response.keySet()) {
        if (key == WebViewPatches.KEY_SCHEMA) continue
        val nested = response.getBundle(key) ?: continue
        out[key] = WebViewPatchResult(
            state = nested.getString(WebViewPatches.KEY_STATE) ?: WebViewPatches.STATE_UNKNOWN,
            scope = nested.getString(WebViewPatches.KEY_SCOPE),
            detail = nested.getString(WebViewPatches.KEY_DETAIL),
        )
    }
    return out
}

internal fun responseToOutcome(result: WebViewPatchResult): WebViewPatchOutcome = when (result.state) {
    WebViewPatches.STATE_APPLIED ->
        if (result.scope == WebViewPatches.SCOPE_NEXT_RENDERER) WebViewPatchOutcome.AppliedFromNextRenderer else WebViewPatchOutcome.Applied
    WebViewPatches.STATE_UNKNOWN, WebViewPatches.STATE_OUTDATED -> WebViewPatchOutcome.NeedsRuntimeUpdate
    // Unsupported, failed, or a state this lib doesn't recognise: not live; carry the detail when there is one.
    else -> WebViewPatchOutcome.Unsupported(result.detail ?: result.state)
}

private fun WebViewPatchOutcome.orThrow(id: String) {
    when (this) {
        WebViewPatchOutcome.Applied -> Unit
        // A required patch that reaches only the next renderer is not live for a WebView reusing a running one.
        WebViewPatchOutcome.AppliedFromNextRenderer -> throw IOException("Unsupported device (patch reaches only the next renderer).")
        WebViewPatchOutcome.NeedsRuntimeUpdate -> throw RuntimeModules.webviewpatch.needsUpdate(id)
        is WebViewPatchOutcome.Unsupported -> throw IOException("Unsupported device ($reason).")
    }
}
