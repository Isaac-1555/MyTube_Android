package com.example.mytube.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.mytube.browser.WebViewManager

/**
 * Full-screen in-app browser for links opened from the current page.
 *
 * The tab's own WebView stays underneath, so a video keeps playing while the
 * linked site is shown. Close returns to the page; Back/Next walk the overlay
 * WebView's own history.
 */
@Composable
fun LinkOverlay(
    webViewManager: WebViewManager,
    modifier: Modifier = Modifier,
) {
    val wv = webViewManager.overlayWebView ?: return
    val title = webViewManager.overlayTitle
    val url = webViewManager.overlayUrl
    val loading = webViewManager.overlayLoading
    val progress = webViewManager.overlayProgress
    val canGoBack = webViewManager.overlayCanGoBack
    val canGoForward = webViewManager.overlayCanGoForward

    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { webViewManager.closeLinkOverlay() }) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                ) {
                    Text(
                        text = title.ifBlank { url },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (title.isNotBlank() && url.isNotBlank()) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { webViewManager.overlayGoBack() },
                    enabled = canGoBack
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                IconButton(
                    onClick = { webViewManager.overlayGoForward() },
                    enabled = canGoForward
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next")
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            if (loading) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            key(wv) {
                AndroidView(
                    factory = { wv },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    onRelease = { view ->
                        runCatching {
                            view.stopLoading()
                            view.destroy()
                        }
                    }
                )
            }
        }
    }
}
