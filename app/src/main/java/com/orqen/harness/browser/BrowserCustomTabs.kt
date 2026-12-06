package com.orqen.harness.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens a URL in the user's own browser (Custom Tabs when available).
 *
 * This used to live inside the AiPASS package. It is provider-independent browser plumbing:
 * the Universal Browser uses it for "Open external browser", and it must survive independently
 * of any particular provider.
 */
object BrowserCustomTabsLauncher {

    /** Opens an HTTPS URL in Custom Tabs, falling back to the system browser. */
    fun launch(context: Context, url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        return runCatching {
            CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setUrlBarHidingEnabled(false)
                .build()
                .launchUrl(context, uri)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            }.getOrDefault(false)
        }
    }
}
