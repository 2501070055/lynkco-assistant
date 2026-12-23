package com.lynkco.assistant.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.lynkco.assistant.ui.components.GalleryHairline
import com.lynkco.assistant.ui.theme.GalleryColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lynkco.assistant.data.GeetestConfig
import com.lynkco.assistant.data.GeetestResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * 加载官方 Geetest v4 WebView 页面 (`gt4-index.html`)，通过 `JSInterface.gt4Notify` 接收滑块校验结果。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GeetestWebViewDialog(
    config: GeetestConfig,
    onSuccess: (GeetestResult) -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }

    val targetUrl = remember(config) {
        val argsJson = JSONObject().apply {
            put("captchaId", config.captchaId)
            put("protocol", "https://")
            put("product", "bind")
            put("language", "zho")
            put("apiServers", JSONArray().put(config.apiServer.ifBlank { "https://captcha4.geely.com" }))
            put("staticServers", JSONArray().put(config.staticServer.ifBlank { "https://captcha4.geely.com/www/js/" }))
        }.toString()
        val base = config.resourcePath.ifBlank { "https://captcha4.geely.com/www/gt4-index.html" }
        "$base?data=${Uri.encode(argsJson)}"
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .height(480.dp),
            shape = RoundedCornerShape(20.dp),
            color = GalleryColors.Background,
            border = BorderStroke(1.dp, GalleryColors.Border),
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "安全验证",
                        style = MaterialTheme.typography.titleMedium,
                        color = GalleryColors.Ink,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Text("取消", color = GalleryColors.InkSecondary)
                    }
                }
                GalleryHairline()

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loading = false
                                            onError(error?.description?.toString() ?: "页面加载失败")
                                        }
                                    }
                                }

                                val bridge = object {
                                    @JavascriptInterface
                                    fun gt4Notify(payload: String) {
                                        post {
                                            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@post
                                            when (obj.optString("type")) {
                                                "ready" -> {
                                                    loading = false
                                                    evaluateJavascript("window.jsBridge && window.jsBridge.callback('showBox')", null)
                                                }
                                                "result" -> {
                                                    val d = obj.optJSONObject("data")
                                                    if (d == null) {
                                                        onError("返回校验数据为空")
                                                        return@post
                                                    }
                                                    val lot = d.optString("lot_number").ifBlank { d.optString("lotNumber") }
                                                    val pass = d.optString("pass_token").ifBlank { d.optString("passToken") }
                                                    val gen = d.opt("gen_time")?.toString()?.ifBlank { null }
                                                        ?: d.optString("genTime")
                                                    val out = d.optString("captcha_output").ifBlank { d.optString("captchaOutput") }
                                                    if (lot.isBlank() || pass.isBlank() || out.isBlank()) {
                                                        onError("校验字段不完整")
                                                    } else {
                                                        onSuccess(GeetestResult(lot, pass, gen, out))
                                                    }
                                                }
                                                "close" -> onDismiss()
                                                "error", "fail" -> {
                                                    val desc = obj.optJSONObject("data")?.toString() ?: payload
                                                    onError(desc)
                                                }
                                            }
                                        }
                                    }
                                }
                                addJavascriptInterface(bridge, "JSInterface")
                                loadUrl(targetUrl)
                            }
                        },
                    )
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }
}
