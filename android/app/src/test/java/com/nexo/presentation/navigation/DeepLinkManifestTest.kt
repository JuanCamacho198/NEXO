package com.nexo.presentation.navigation

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.nexo.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Resolves every app link the way a browser does: an implicit VIEW intent with no
 * component. `InstallDeepLinkTest` hands the intent straight to `onNewIntent` with an
 * explicit class, so it never exercises the manifest filters.
 */
@RunWith(RobolectricTestRunner::class)
class DeepLinkManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun addonLinks_resolveToMainActivity() {
        for (scheme in SCHEMES) {
            assertResolves("$scheme://install?url=https%3A%2F%2Fexample.test%2Fmanifest.json")
            assertResolves("$scheme://collection?url=https%3A%2F%2Fexample.test%2Fset.json")
        }
    }

    @Test
    fun authLinks_resolveToMainActivity() {
        for (scheme in SCHEMES) {
            assertResolves("$scheme://auth/callback?code=abc")
            assertResolves("$scheme://auth/reset-password#access_token=abc")
            assertResolves("$scheme://auth/confirm#access_token=abc")
        }
    }

    @Test
    fun unknownLinks_stayUnresolved() {
        for (scheme in SCHEMES) {
            assertEquals(emptyList<String>(), resolve("$scheme://auth/other"))
            assertEquals(emptyList<String>(), resolve("$scheme://unknown?url=https%3A%2F%2Fexample.test"))
        }
    }

    private fun assertResolves(link: String) = assertEquals(link, listOf(MainActivity::class.java.name), resolve(link))

    private fun resolve(link: String): List<String> =
        context.packageManager
            .queryIntentActivities(
                Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE),
                PackageManager.MATCH_DEFAULT_ONLY,
            ).map { it.activityInfo.name }

    private companion object {
        val SCHEMES = listOf("nexo", "nextpage")
    }
}
