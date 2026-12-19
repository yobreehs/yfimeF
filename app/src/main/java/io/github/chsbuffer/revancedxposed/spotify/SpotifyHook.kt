package io.github.chsbuffer.revancedxposed.spotify

import android.app.Application
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import io.github.chsbuffer.revancedxposed.BaseHook
import io.github.chsbuffer.revancedxposed.injectHostClassLoaderToSelf
import io.github.chsbuffer.revancedxposed.settings.ModuleSettings
import io.github.chsbuffer.revancedxposed.spotify.misc.HideAnnoyingWindows
import io.github.chsbuffer.revancedxposed.spotify.misc.PlaybackDiagnostics
import io.github.chsbuffer.revancedxposed.spotify.misc.RegionProxy
import io.github.chsbuffer.revancedxposed.spotify.misc.ShowUnavailableTracks
import io.github.chsbuffer.revancedxposed.spotify.misc.UnlockPremium
import io.github.chsbuffer.revancedxposed.spotify.misc.privacy.SanitizeSharingLinks
import io.github.chsbuffer.revancedxposed.spotify.misc.widgets.FixThirdPartyLaunchersWidgets
import kotlin.reflect.KFunction0

@Suppress("UNCHECKED_CAST")
class SpotifyHook(
    internal val appContext: Application, lpparam: LoadPackageParam
) : BaseHook(appContext, lpparam) {

    init {
        // Must happen before `hooks` is built: UnlockPremium reads its flags while being selected.
        ModuleSettings.attach(appContext)
        // Must happen before Spotify's HTTP stack creates its first client. The feature is opt-in
        // and a no-op when disabled.
        RegionProxy.install(appContext)
    }

    private fun enabled(key: String) = ModuleSettings.isEnabled(key)

    /**
     * Compare the installed Spotify versionName (e.g. 9.2.10.3040) with a dotted threshold.
     * Used to select version-specific hook points at runtime, since the test-only
     * [io.github.chsbuffer.revancedxposed.RequireAppVersion] annotation is not enforced by the
     * hook resolver.
     */
    fun isAppVersionAtLeast(version: String): Boolean {
        val current = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull().orEmpty()
        return compareVersionNames(current, version) >= 0
    }

    override val hooks: Array<KFunction0<Unit>> = buildList {
        add(::Extension)
        if (enabled(ModuleSettings.SANITIZE_SHARING_LINKS)) add(::SanitizeSharingLinks)
        // UnlockPremium also contains the ad-blocking hooks, so it is needed if either is on.
        if (enabled(ModuleSettings.PREMIUM_UNLOCK) || enabled(ModuleSettings.BLOCK_ADS)) {
            add(::UnlockPremium)
        }
        if (enabled(ModuleSettings.HIDE_ANNOYING_WINDOWS)) add(::HideAnnoyingWindows)
        add(::FixThirdPartyLaunchersWidgets)
        if (enabled(ModuleSettings.SHOW_UNAVAILABLE_TRACKS)) add(::ShowUnavailableTracks)
        // Diagnostic-only: logs player state/errors so "track stops after a few seconds" reports can
        // be explained from `adb logcat -s revanced:*`. Changes no behaviour.
        add(::PlaybackDiagnostics)
    }.toTypedArray()

    fun Extension() {
        // load stubbed spotify classes
        injectHostClassLoaderToSelf(this::class.java.classLoader!!, classLoader)
    }
}

private fun compareVersionNames(a: String, b: String): Int {
    val aParts = a.split('.')
    val bParts = b.split('.')
    val length = maxOf(aParts.size, bParts.size)
    for (i in 0 until length) {
        val left = aParts.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
        val right = bParts.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
        if (left != right) return left.compareTo(right)
    }
    return 0
}
