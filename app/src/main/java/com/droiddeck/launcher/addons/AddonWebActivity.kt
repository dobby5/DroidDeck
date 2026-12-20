package com.droiddeck.launcher.addons

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.droiddeck.launcher.R
import com.droiddeck.launcher.ui.BackLink
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.LocalPalette
import com.droiddeck.launcher.ui.SecondaryButton
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A page an add-on opened with `app.web.open`, kept here so its credentials never travel in an Intent. */
internal class AddonWebPage(val addon: String, val title: String, val target: Target, val script: String?) {
    sealed interface Target {
        /** A page the add-on's program serves on a Unix socket, reached through a [LocalProxy] with [headers] added. */
        class Socket(val path: String, val headers: List<Pair<String, String>>) : Target

        /** An https page; links to hosts [allows] refuses stay closed. */
        class Url(val url: String, val allows: (String) -> Boolean) : Target
    }

    companion object {
        private val pages = ConcurrentHashMap<String, AddonWebPage>()
        private val shown = ConcurrentHashMap<String, WeakReference<Activity>>()

        fun open(context: Context, page: AddonWebPage) {
            close(page.addon)
            val key = UUID.randomUUID().toString()
            pages[key] = page
            context.startActivity(Intent(context, AddonWebActivity::class.java).putExtra(EXTRA_KEY, key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        fun close(addon: String) {
            pages.entries.removeIf { it.value.addon == addon }
            shown.remove(addon)?.get()?.let { a -> a.runOnUiThread { a.finish() } }
        }

        internal fun take(key: String?): AddonWebPage? = key?.let(pages::get)

        internal fun showing(page: AddonWebPage, activity: Activity) { shown[page.addon] = WeakReference(activity) }

        internal fun gone(page: AddonWebPage, activity: Activity) {
            shown.remove(page.addon, shown[page.addon]?.takeIf { it.get() === activity })
            pages.entries.removeIf { it.value === page }
        }

        internal const val EXTRA_KEY = "page"
    }
}

class AddonWebActivity : ComponentActivity() {
    private var web: WebView? = null
    private var page: AddonWebPage? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = AddonWebPage.take(intent.getStringExtra(AddonWebPage.EXTRA_KEY)) ?: return finish()
        this.page = page
        AddonWebPage.showing(page, this)
        setContent { DroidDeckTheme(appScale = com.droiddeck.launcher.core.AppUiPrefs.scale(this)) { Screen(page) } }
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        if (isFinishing) page?.let { AddonWebPage.gone(it, this) }
        super.onDestroy()
    }

    @Composable
    private fun Screen(page: AddonWebPage) {
        val colors = MaterialTheme.colorScheme
        val pal = LocalPalette.current
        val proxy = remember(page) { (page.target as? AddonWebPage.Target.Socket)?.let { t -> runCatching { LocalProxy(t.path, t.headers) }.getOrNull() } }
        DisposableEffect(proxy) { onDispose { proxy?.close() } }
        val url = proxy?.url ?: (page.target as? AddonWebPage.Target.Url)?.url
        BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: finish() }
        Column(Modifier.fillMaxSize().background(colors.background)) {
            Row(
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                BackLink(stringResource(R.string.mode_back), compact = true) { finish() }
                Text(page.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onBackground, maxLines = 1)
                Box(Modifier.weight(1f))
                (page.target as? AddonWebPage.Target.Url)?.url?.let { Text(Uri.parse(it).authority.orEmpty(), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant, maxLines = 1) }
                SecondaryButton(stringResource(R.string.addons_web_reload), compact = true) { web?.reload() }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
            if (url != null) {
                val view = remember(url) { webView(page, url, proxy?.cookie) }
                AndroidView({ view }, Modifier.fillMaxSize())
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(page: AddonWebPage, url: String, cookie: String?): WebView = WebView(this).apply {
        web?.destroy()
        web = this
        setBackgroundColor(0xFF0A0B0D.toInt())
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        val origin = Uri.parse(url).authority
        val local = page.target is AddonWebPage.Target.Socket
        fun allowed(target: Uri) = if (local) target.authority == origin
            else target.scheme == "https" && target.host?.let((page.target as AddonWebPage.Target.Url).allows) == true
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (!local || request.url.authority == origin) null else WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !allowed(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                page.script?.let { view.evaluateJavascript(it, null) }
            }
        }
        if (cookie == null) loadUrl(url) else {
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(true)
            cookies.setCookie(url, "$cookie; HttpOnly; SameSite=Strict") { loadUrl(url) }
        }
    }
}
