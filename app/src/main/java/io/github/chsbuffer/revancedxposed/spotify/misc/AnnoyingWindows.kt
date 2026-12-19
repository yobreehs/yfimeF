package io.github.chsbuffer.revancedxposed.spotify.misc

import app.revanced.extension.shared.Logger
import io.github.chsbuffer.revancedxposed.settings.ModuleSettings
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.util.Locale

internal fun isPremiumOfferUri(uri: String): Boolean {
    if (!uri.startsWith("spotify:", ignoreCase = true)) return false
    val normalized = uri.lowercase(Locale.ROOT)
    return normalized.contains("upsell") ||
            normalized.contains("pm-bottomsheet-dialog") ||
            normalized.contains("premium-offer") ||
            normalized.contains("premium_merchandising") ||
            // On-demand trial dialogs/sheets ("try 3 months for free", plan overview, ...)
            normalized.contains("on-demand-trial") ||
            normalized.contains("activate_premium_trial") ||
            normalized.contains("trial_reminder")
}

fun SpotifyHook.HideAnnoyingWindows() {
    if (!ModuleSettings.isEnabled(ModuleSettings.HIDE_ANNOYING_WINDOWS)) return
    AutoHideRegionDialog()
    runCatching {
        val methods = ::premiumOfferNavigationFingerprint.dexMethodList
        check(methods.isNotEmpty()) { "premium offer navigation fingerprint returned no methods" }
        methods.forEach { method ->
            runCatching {
                method.hookMethod {
                    before { param ->
                        val uri = param.args.getOrNull(0) as? String ?: return@before
                        if (!isPremiumOfferUri(uri)) return@before
                        Logger.printInfo {
                            "Hiding premium offer navigation: ${uri.substringBefore('?')}"
                        }
                        param.result = null
                    }
                }
            }.onFailure {
                Logger.printException({ "Annoying windows: navigation hook failed" }, it)
            }
        }
        Logger.printInfo { "Annoying windows: offer navigation guard installed" }
    }.onFailure {
        Logger.printException({ "Annoying windows: offer navigation guard failed" }, it)
    }
}
