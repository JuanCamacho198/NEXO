package com.nexo.data.session

import android.content.Context
import com.nexo.domain.model.AuthSession

/** The name, email and photo last seen for an account, kept for when the session carries none. */
data class CachedAccountProfile(
    val displayName: String?,
    val email: String?,
    val photoUrl: String?,
)

interface AccountProfileStore {
    fun load(owner: String?): CachedAccountProfile?

    fun save(
        owner: String?,
        profile: CachedAccountProfile,
    )

    fun clear(owner: String?)
}

/**
 * `nexo_account_profile__{userId}`, the per-account file pattern of [AccountPreferences].
 * The anonymous/local session has no owner, so it reads and writes nothing.
 */
class AccountProfilePreferences(
    context: Context,
) : AccountProfileStore {
    private val appContext = context.applicationContext

    override fun load(owner: String?): CachedAccountProfile? {
        val prefs = prefs(owner) ?: return null
        return CachedAccountProfile(
            displayName = prefs.getString(KEY_NAME, null),
            email = prefs.getString(KEY_EMAIL, null),
            photoUrl = prefs.getString(KEY_PHOTO, null),
        ).takeIf { it.hasAny() }
    }

    override fun save(
        owner: String?,
        profile: CachedAccountProfile,
    ) {
        prefs(owner)
            ?.edit()
            ?.putString(KEY_NAME, profile.displayName)
            ?.putString(KEY_EMAIL, profile.email)
            ?.putString(KEY_PHOTO, profile.photoUrl)
            ?.apply()
    }

    override fun clear(owner: String?) {
        prefs(owner)?.edit()?.clear()?.apply()
    }

    private fun prefs(owner: String?) =
        AccountPreferences
            .fileNameForOwner(PREFS_NAME, owner)
            ?.let { appContext.getSharedPreferences(it, Context.MODE_PRIVATE) }

    private companion object {
        const val PREFS_NAME = "nexo_account_profile"
        const val KEY_NAME = "display_name"
        const val KEY_EMAIL = "email"
        const val KEY_PHOTO = "photo_url"
    }
}

/** What is worth caching from this session, or `null` when it carries no profile at all. */
fun AuthSession.toCachedProfile(): CachedAccountProfile? =
    CachedAccountProfile(
        displayName = displayName.nonBlank(),
        email = email.nonBlank(),
        photoUrl = photoUrl.nonBlank(),
    ).takeIf { it.hasAny() }

/**
 * Fills the profile fields the session lacks (offline, or still loading) from [cached].
 * Fields the session does carry always win.
 */
fun AuthSession.withCachedProfile(cached: CachedAccountProfile?): AuthSession {
    if (cached == null) return this
    return copy(
        displayName = displayName.nonBlank() ?: cached.displayName,
        email = email.nonBlank() ?: cached.email,
        photoUrl = photoUrl.nonBlank() ?: cached.photoUrl,
    )
}

private fun CachedAccountProfile.hasAny(): Boolean = displayName != null || email != null || photoUrl != null

private fun String?.nonBlank(): String? = this?.takeIf { it.isNotBlank() }
