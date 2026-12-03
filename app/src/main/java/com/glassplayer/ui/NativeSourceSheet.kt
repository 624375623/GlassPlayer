package com.glassplayer.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.glassplayer.data.ResourceLink
import com.glassplayer.data.ResourceSource
import io.github.neoruaa.glasmio.core.GlasmioTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 内嵌原始模式：直接在内置 WebView 里打开对方站点，用户像用浏览器一样自己搜。
 * 只要当前页面是夸克分享页（pan.quark.cn/s/…），点「解析此页」就把 URL 交给外层，
 * 复用原有的分享预览 / 转存流程。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NativeSourceSheet(
    source: ResourceSource,
    initialUrl: String,
    onDismiss: () -> Unit,
    onResolve: (ResourceLink) -> Unit,
) {
    val colors = GlasmioTheme.colors
    val context = LocalContext.current
    val surface = if (colors.isDark) Color(0xFF141518) else Color(0xFFFAFAFC)
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var title by remember { mutableStateOf(source.label) }
    var hint by remember { mutableStateOf<String?>(null) }
    // 用数组当引用槽，避免在 composition 里写 State 触发额外重组
    val webHolder = remember { arrayOfNulls<WebView>(1) }

    BackHandler {
        val web = webHolder[0]
        if (web != null && web.canGoBack()) web.goBack() else onDismiss()
    }

    // 关窗时彻底回收 WebView，否则每次进原站都会漏一个带 JS 引擎的实例
    DisposableEffect(Unit) {
        onDispose {
            webHolder[0]?.let { web ->
                runCatching {
                    web.stopLoading()
                    web.loadUrl("about:blank")
                    web.destroy()
                }
                webHolder[0] = null
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(surface)
                .windowInsetsPadding(WindowInsets.systemBars),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = source.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.content,
                        maxLines = 1,
                    )
                    Text(
                        text = currentUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.content.copy(alpha = 0.45f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                GlassPill(text = "关闭", onClick = onDismiss)
            }

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            setSupportMultipleWindows(true)
                            javaScriptCanOpenWindowsAutomatically = true
                            // 盘搜站不少是 http 页面，里面又要加载 https 资源
                            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            cacheMode = WebSettings.LOAD_DEFAULT
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                val url = request.url.toString()
                                // 只放行网页；quark:// intent:// 之类的跳转直接吃掉，别把用户甩出应用
                                return !(url.startsWith("http://") || url.startsWith("https://"))
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                url?.takeIf { it.isNotBlank() }?.let { currentUrl = it }
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                url?.takeIf { it.isNotBlank() }?.let { currentUrl = it }
                                view.title?.takeIf { it.isNotBlank() }?.let { title = it }
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onReceivedTitle(view: WebView, t: String?) {
                                t?.takeIf { it.isNotBlank() }?.let { title = it }
                            }

                            // target=_blank 的新窗口直接在当前 WebView 里打开，否则点了没反应
                            override fun onCreateWindow(
                                view: WebView,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message,
                            ): Boolean {
                                val bridge = WebView(view.context)
                                bridge.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        v: WebView,
                                        request: WebResourceRequest,
                                    ): Boolean {
                                        view.loadUrl(request.url.toString())
                                        return true
                                    }
                                }
                                (resultMsg.obj as WebView.WebViewTransport).webView = bridge
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        webHolder[0] = this
                        loadUrl(initialUrl)
                    }
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassPill(
                    text = "后退",
                    onClick = { webHolder[0]?.let { if (it.canGoBack()) it.goBack() } },
                )
                GlassPill(
                    text = "刷新",
                    onClick = { webHolder[0]?.reload() },
                )
                Spacer(Modifier.weight(1f))
                GlassPill(
                    text = "解析此页",
                    selected = true,
                    onClick = {
                        val url = webHolder[0]?.url ?: currentUrl
                        val link = parseQuarkShare(url, title, source.label)
                            // 有些站不跳转，只给你「复制链接」：那就顺手接一下剪贴板
                            ?: clipboardQuarkLink(context, title, source.label)
                        if (link == null) {
                            hint = "当前页不是夸克分享页，点进 pan.quark.cn/s/… 后再解析"
                        } else {
                            hint = null
                            onResolve(link)
                        }
                    },
                )
            }

            hint?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.content.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                )
            }
        }
    }
}

/** 从当前页面 URL 抽出夸克分享；顺带带上 pwd 提取码。 */
private fun parseQuarkShare(url: String, pageTitle: String, site: String): ResourceLink? {
    val match = Regex("""https?://pan\.quark\.cn/s/([A-Za-z0-9]+)""").find(url) ?: return null
    val pwdId = match.groupValues[1]
    val pwd = Regex("""[?&#]pwd=([A-Za-z0-9]{4})""").find(url)?.groupValues?.get(1).orEmpty()
    val share = "https://pan.quark.cn/s/$pwdId" + if (pwd.isNotBlank()) "?pwd=$pwd" else ""
    return ResourceLink(
        type = "quark",
        url = share,
        password = pwd,
        note = pageTitle.ifBlank { "夸克分享 $pwdId" },
        datetime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()),
        source = "内嵌原站",
        site = site,
    )
}

/** 兜底：站点只给了「复制链接」时，从剪贴板里捞夸克分享。 */
private fun clipboardQuarkLink(
    context: android.content.Context,
    pageTitle: String,
    site: String,
): ResourceLink? {
    val clip = runCatching {
        (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .primaryClip
    }.getOrNull() ?: return null
    if (clip.itemCount == 0) return null
    val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    val url = Regex("""https?://pan\.quark\.cn/s/[A-Za-z0-9]+(\?pwd=[A-Za-z0-9]+)?""")
        .find(text)?.value ?: return null
    return parseQuarkShare(url, pageTitle, site)
}
