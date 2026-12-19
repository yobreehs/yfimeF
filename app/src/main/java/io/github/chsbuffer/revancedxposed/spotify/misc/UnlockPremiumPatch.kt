package io.github.chsbuffer.revancedxposed.spotify.misc

import app.revanced.extension.shared.Logger
import app.revanced.extension.spotify.misc.UnlockPremiumPatch
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.chsbuffer.revancedxposed.callMethod
import io.github.chsbuffer.revancedxposed.findFieldOrNull
import io.github.chsbuffer.revancedxposed.settings.ModuleSettings
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * Unlocks Spotify Premium and removes ad surfaces.
 *
 * Every block below is isolated with [guarded]: if the app changes a hooked class/method on a new
 * version, only that block is lost and is logged instead of silently disabling premium, ad removal
 * and the pendragon block all at once (which previously happened because one exception killed the
 * whole hook function).
 */
@Suppress("UNCHECKED_CAST")
fun SpotifyHook.UnlockPremium() {
    val premiumUnlock = ModuleSettings.isEnabled(ModuleSettings.PREMIUM_UNLOCK)
    val blockAds = ModuleSettings.isEnabled(ModuleSettings.BLOCK_ADS)

    Logger.printInfo {
        "Femify active: premium unlock=$premiumUnlock, ad block=$blockAds"
    }

    // Override the attributes map entries in the product state getter/converter.
    if (isAppVersionAtLeast("9.2.10.0")) {
        guarded("productStateStringAttributesFingerprint") {
            ::productStateStringAttributesFingerprint.hookMethod {
                after { param ->
                    val attributes = param.result as? MutableMap<String, String> ?: return@after
                    if (premiumUnlock) {
                        UnlockPremiumPatch.overrideStringAttributes(attributes)
                    } else {
                        // Premium spoof is off: keep the server values, but still dump them once so bug
                        // reports show what the client actually believes about the account.
                        UnlockPremiumPatch.logProductStateStringAttributes(attributes)
                    }
                }
            }
        }
    } else {
        guarded("productStateProtoFingerprint") {
            ::productStateProtoFingerprint.hookMethod {
                val field = ::attributesMapField.field
                before { param ->
                    val attributes = field.get(param.thisObject) as Map<String, *>
                    if (premiumUnlock) {
                        UnlockPremiumPatch.overrideAttributes(attributes)
                    } else {
                        UnlockPremiumPatch.logProductState(attributes)
                    }
                }
            }
        }
    }

    // Add the query parameter trackRows to show popular tracks in the artist page.
    // 9.2.10 removed the old query builder altogether (the literals trackRows /
    // checkDeviceCapability / device_type:tablet no longer exist in the dex).
    guarded("buildQueryParametersFingerprint") {
        if (!premiumUnlock) return@guarded
        if (isAppVersionAtLeast("9.2.10.0")) {
            Logger.printInfo {
                "UnlockPremium: buildQueryParameters hook unavailable on Spotify 9.2.10+; skipping"
            }
            return@guarded
        }
        ::buildQueryParametersFingerprint.hookMethod {
            after { param ->
                val result = param.result
                val FIELD = "checkDeviceCapability"
                if (result.toString().contains("${FIELD}=")) {
                    val originalArgs = param.args.copyOf()
                    if (originalArgs.size > 1) {
                        originalArgs[1] = true
                    }
                    param.result = XposedBridge.invokeOriginalMethod(
                        param.method, param.thisObject, originalArgs
                    )
                }
            }
        }
    }

    // Enable choosing a specific song/artist via Google Assistant.
    guarded("contextFromJsonFingerprint") {
        if (!premiumUnlock) return@guarded
        ::contextFromJsonFingerprint.hookMethod {
            fun removeStationString(clazz: Class<*>, obj: Any, name: String) {
                val field = clazz.findFieldOrNull(name) ?: return
                val value = runCatching { field.get(obj) as? String }.getOrNull() ?: return
                runCatching { field.set(obj, UnlockPremiumPatch.removeStationString(value)) }
            }

            after { param ->
                val result = param.result ?: return@after
                val clazz = result.javaClass
                removeStationString(clazz, result, "uri")
                removeStationString(clazz, result, "url")
            }
        }
    }

    // Disable forced shuffle when asking for an album/playlist via Google Assistant.
    guarded("AutoValue_PlayerOptionOverrides.Builder.build") {
        if (!premiumUnlock) return@guarded
        XposedHelpers.findAndHookMethod(
            "com.spotify.player.model.command.options.AutoValue_PlayerOptionOverrides\$Builder",
            classLoader,
            "build",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    // Never let an exception escape into Spotify's player code.
                    try {
                        param.thisObject.callMethod("shufflingContext", false)
                    } catch (t: Throwable) {
                        Logger.printException({ "UnlockPremium: shufflingContext override failed" }, t)
                    }
                }
            })
    }

    // Hook the method which adds context menu items and return before adding
    // any Premium upsell item.
    guarded("contextMenuViewModel constructors") {
        if (!premiumUnlock) return@guarded
        val contextMenuViewModelClazz = ::contextMenuViewModelClass.clazz
        val contextMenuItemInterfaceClazz = ::contextMenuItemInterface.clazz
        val premiumItemResIdField = ::contextMenuPremiumItemResIdField.field

        XposedBridge.hookAllConstructors(
            contextMenuViewModelClazz, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val parameterTypes = (param.method as Constructor<*>).parameterTypes
                    Logger.printDebug {
                        "ContextMenuViewModel(${parameterTypes.joinToString(",") { it.name }})"
                    }
                    for (i in 0 until param.args.size) {
                        if (parameterTypes[i].name != "java.util.List") continue
                        val original = param.args[i] as? List<*> ?: continue
                        Logger.printDebug { "List value type: ${original.firstOrNull()?.javaClass}" }
                        val filtered = original.filter { item ->
                            item == null || !isPremiumUpsellItem(
                                item, contextMenuItemInterfaceClazz, premiumItemResIdField
                            )
                        }
                        param.args[i] = filtered
                        Logger.printDebug { "Filtered ${original.size - filtered.size} context menu items." }
                    }
                }
            })
    }

    if (isAppVersionAtLeast("9.2.10.0")) {
        // 9.2.10 R8-inlined the structure getters and renamed `sections_` to `a`; hook the
        // model mappers that consume the structures instead.
        guarded("homeSectionMapperFingerprint") {
            if (!blockAds) return@guarded
            ::homeSectionMapperFingerprint.hookMethod {
                after { param ->
                    val section = param.args.getOrNull(0) ?: return@after
                    runCatching { UnlockPremiumPatch.isHomeAdSection(section) }
                        .onSuccess { isAd ->
                            if (isAd) {
                                val typeId = runCatching {
                                    UnlockPremiumPatch.getSectionTypeId(section)
                                }.getOrDefault(-1)
                                Logger.printInfo {
                                    "Removing ads section from home mapper (sectionType=$typeId)"
                                }
                                param.result = null
                            }
                        }
                        .onFailure { err ->
                            Logger.printException(
                                { "Home ad mapper section inspection failed" }, err
                            )
                        }
                }
            }
        }
        guarded("browseSectionMapperFingerprint") {
            if (!blockAds) return@guarded
            ::browseSectionMapperFingerprint.hookMethod {
                before { param ->
                    val resolvedBrowse = param.args.getOrNull(0) ?: return@before
                    val structure = readObjectFieldOrNull(resolvedBrowse, "b") ?: return@before
                    val sections = readObjectFieldOrNull(structure, "a") as? MutableList<*>
                        ?: return@before
                    runCatching {
                        sections.makeSectionsMutable()
                        UnlockPremiumPatch.removeBrowseSections(sections)
                    }.onFailure { err ->
                        Logger.printException({ "Browse ad mapper hook failed" }, err)
                    }
                }
            }
        }
        guarded("npvScrollSectionMapperFingerprint") {
            if (!blockAds) return@guarded
            ::npvScrollSectionMapperFingerprint.hookMethod {
                before { param ->
                    val payload = param.args.getOrNull(0) ?: return@before
                    val response = if (payload.javaClass.name.endsWith("NpvScrollResponse")) {
                        payload
                    } else {
                        readObjectFieldOrNull(payload, "b")
                    }
                    if (response == null || !response.javaClass.name.endsWith("NpvScrollResponse")) {
                        return@before
                    }
                    val structure = readObjectFieldOrNull(response, "b") ?: return@before
                    if (!structure.javaClass.name.endsWith("NpvScrollStructure")) return@before
                    val sections = readObjectFieldOrNull(structure, "a") as? MutableList<*>
                        ?: return@before
                    runCatching {
                        sections.makeSectionsMutable()
                        UnlockPremiumPatch.removeNpvBrandAdSections(sections)
                    }.onFailure { err ->
                        Logger.printException({ "Npv scroll ad mapper hook failed" }, err)
                    }
                }
            }
        }
    } else {
        // Remove ads sections from home.
        guarded("homeStructureGetSectionsFingerprint") {
            if (!blockAds) return@guarded
            ::homeStructureGetSectionsFingerprint.hookMethod {
                after { param ->
                    val sections = param.result
                    sections.makeSectionsMutable()
                    UnlockPremiumPatch.removeHomeSections(param.result as MutableList<*>)
                }
            }
        }
        // Remove ads sections from browser.
        guarded("browseStructureGetSectionsFingerprint") {
            if (!blockAds) return@guarded
            ::browseStructureGetSectionsFingerprint.hookMethod {
                after { param ->
                    val sections = param.result
                    sections.makeSectionsMutable()
                    UnlockPremiumPatch.removeBrowseSections(param.result as MutableList<*>)
                }
            }
        }

        // Remove the embedded brand-ad card from the Now Playing View scroll feed (the banner shown
        // below the lyrics card).
        guarded("npvScrollStructureGetSectionsFingerprint") {
            if (!blockAds) return@guarded
            ::npvScrollStructureGetSectionsFingerprint.hookMethod {
                after { param ->
                    val sections = param.result
                    sections.makeSectionsMutable()
                    UnlockPremiumPatch.removeNpvBrandAdSections(param.result as MutableList<*>)
                }
            }
        }
    }

    // Remove pendragon (pop up ads) requests and return the errors instead.
    guarded("pendragon replaceFetchRequestSingleWithError") {
        if (!blockAds) return@guarded
        val replaceFetchRequestSingleWithError = object : XC_MethodHook() {
            val justMethod =
                DexMethod("Lio/reactivex/rxjava3/core/Single;->just(Ljava/lang/Object;)Lio/reactivex/rxjava3/core/Single;").toMethod()

            val onErrorField =
                DexField("Lio/reactivex/rxjava3/internal/operators/single/SingleOnErrorReturn;->b:Lio/reactivex/rxjava3/functions/Function;").toField()

            override fun afterHookedMethod(param: MethodHookParam) {
                if (!param.result.javaClass.name.endsWith("SingleOnErrorReturn")) return
                val justError = justMethod.invoke(null, onErrorField.get(param.result))
                param.result = justError
            }
        }

        ::pendragonJsonFetchMessageRequestFingerprint.hookMethod(replaceFetchRequestSingleWithError)
        ::pendragonJsonFetchMessageListRequestFingerprint.hookMethod(replaceFetchRequestSingleWithError)
    }

    // Playback diagnostics. Release builds of Spotify log nothing, so a track that stalls or is
    // skipped leaves no trace in logcat. Every betamax (playback engine) failure is logged here,
    // including its message, so the next recording explains why the player moved to the next track.
    guarded("playbackExceptionLogging") {
        PLAYBACK_EXCEPTION_CLASSES.forEach { className ->
            val clazz = runCatching { classLoader.loadClass(className) }.getOrNull() ?: return@forEach
            runCatching {
                XposedBridge.hookAllConstructors(clazz, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val details = param.args.joinToString(", ") { it?.toString() ?: "null" }
                        Logger.printInfo { "Playback exception ${clazz.simpleName}: $details" }
                    }
                })
            }.onSuccess {
                Logger.printDebug { "Playback diagnostics: watching ${clazz.simpleName}" }
            }.onFailure { err ->
                Logger.printDebug { "Playback diagnostics: cannot watch ${clazz.simpleName}: ${err.javaClass.simpleName}" }
            }
        }
    }
}

/**
 * Playback engine (betamax) failures worth logging. They cover the cases that make a track stop
 * after a few seconds: unplayable tracks, a killed player, a broken manifest, storage/drm issues.
 */
/**
 * Diagnostic-only hooks: Spotify's player is native and logs nothing in a release build, so the only
 * way to tell *why* a track stops is to watch the two models the Java layer builds from it —
 * `PlayerState` (position/duration/buffering of the current track) and `PlayerError` (the error type
 * plus the server's `reasons` string). No behaviour is changed here.
 */
fun SpotifyHook.PlaybackDiagnostics() {
    guarded("playerStateLogging") {
        val stateClass = classLoader.loadClass("com.spotify.player.model.AutoValue_PlayerState")
        XposedBridge.hookAllConstructors(stateClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                // Never let a diagnostic throw into Spotify's state constructor: that would break
                // the player and the UI instead of only losing a log line.
                runCatching { logPlayerState(param.thisObject) }
            }
        })
        Logger.printDebug { "Playback diagnostics: watching PlayerState" }
    }

    guarded("playerErrorLogging") {
        val errorClass = classLoader.loadClass("com.spotify.player.model.AutoValue_PlayerError")
        XposedBridge.hookAllConstructors(errorClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching { Logger.printInfo { "Playback error: ${param.thisObject}" } }
            }
        })
        Logger.printDebug { "Playback diagnostics: watching PlayerError" }
    }
}

/**
 * Hides the exact "You can only use Spotify abroad for 14 days" dialog.
 *
 * The dialog is built in the login/adaptive-auth screen (`p.a61.a`) and installed through
 * `a61.b(idf0)`. `idf0.a` is the title; comparing it with the app's own localized string means the
 * other login dialogs (network error, email already taken, passkey errors) are untouched.
 * The setting is read once at process start, like every other Femify switch.
 */
fun SpotifyHook.AutoHideRegionDialog() {
    if (!ModuleSettings.isEnabled(ModuleSettings.HIDE_ANNOYING_WINDOWS)) return
    if (ModuleSettings.isEnabled(ModuleSettings.FORCE_SHOW_REGION_DIALOG)) {
        Logger.printInfo { "Region dialog: forced visible by experimental setting" }
        return
    }

    guarded("loginAbroadDialogAutoHide") {
        val titleId = runCatching {
            XposedHelpers.getStaticIntField(
                classLoader.loadClass("com.spotify.music.R\$string"),
                "legacy_error_dialog_login_abroad_restriction",
            )
        }.getOrElse {
            if (isAppVersionAtLeast("9.2.10.0")) 0x7f121685 else 0x7f1315ec
        }
        val abroadTitle = appContext.getString(titleId)

        ::loginAbroadDialogShowFingerprint.hookMethod {
            before { param ->
                val dialog = param.args.getOrNull(0) ?: return@before
                val title = runCatching {
                    XposedHelpers.getObjectField(dialog, "a") as? String
                }.getOrNull()
                if (title == abroadTitle) {
                    Logger.printInfo { "Hiding Spotify abroad restriction dialog" }
                    // Setting a result in `before` skips the original method; for a void method
                    // this means the ComposeView never gets the dialog.
                    param.result = null
                }
            }
        }
    }
}

private var lastStateKey: String? = null
private var lastStateAt: Long = 0L

@Suppress("UNCHECKED_CAST")
private fun logPlayerState(state: Any) {
    fun read(name: String): Any? = runCatching { XposedHelpers.callMethod(state, name) }.getOrNull()

    val track = read("track").toString()
    val index = read("index").toString()
    val playing = read("isPlaying")
    val buffering = read("isBuffering")
    val paused = read("isPaused")
    val position = read("positionAsOfTimestamp").toString()
    val duration = read("duration").toString()

    // State objects are rebuilt on every emission; log on change, plus a heartbeat every 3 s so a
    // frozen position (audio data stopped, UI still interpolating) is visible.
    val key = "$track|$index|$playing|$buffering|$paused"
    val now = System.currentTimeMillis()
    if (key == lastStateKey && now - lastStateAt < 3_000) return
    lastStateKey = key
    lastStateAt = now

    Logger.printInfo {
        "Playback state: track=$track index=$index pos=$position dur=$duration " +
                "playing=$playing buffering=$buffering paused=$paused"
    }
}

private val PLAYBACK_EXCEPTION_CLASSES = listOf(
    "com.spotify.betamax.player.exception.BetamaxException",
    "com.spotify.betamax.player.exception.BetamaxPlaybackException",
    "com.spotify.betamax.player.exception.UnplayablePlaybackException",
    "com.spotify.betamax.player.exception.PlaybackKilledException",
    "com.spotify.betamax.player.exception.ManifestLoadException",
    "com.spotify.betamax.playerimpl.tracking.PendingStorageException",
    "com.spotify.betamax.playerimpl.exo.AudioSinkProcessingException",
    "com.spotify.betamax.offline.LicensePreparationException",
    "com.spotify.betamax.common.drm.DrmException",
    "com.spotify.betamax.common.drm.DrmLicenseServerException",
    "com.spotify.betamax.common.SunsetUpgradeRequiredException",
)

/**
 * Run [block], logging any exception. Used so that a single broken hook on a new app version
 * cannot disable all other premium hooks.
 */
private inline fun guarded(name: String, block: () -> Unit) {
    try {
        block()
    } catch (err: Throwable) {
        Logger.printException({ "UnlockPremium: hook '$name' failed with ${err.javaClass.simpleName}" }, err)
    }
}

/**
 * Protobuf repeated-field lists guard their mutability with a boolean flag on their base class
 * (`p.i9` in 9.2.0, `p.h8` in 9.2.10, both field `a`). The flag can be primitive or boxed and,
 * importantly, it lives on a superclass: checking only `javaClass.declaredFields` misses it and
 * every `remove()` throws `UnsupportedOperationException`, which is exactly why ad sections
 * stopped disappearing in 9.2.0.
 *
 * Walk the whole hierarchy and prefer the conventional `a` field. Setting every boolean we find
 * would be dangerous (some list implementations have unrelated flags), so only one is written.
 */
private fun Any.makeSectionsMutable() {
    val candidates = generateSequence(javaClass) { it.superclass }
        .takeWhile { it != Any::class.java }
        .flatMap { clazz -> clazz.declaredFields.asSequence() }
        .filter { !Modifier.isStatic(it.modifiers) }
        .filter { it.type == Boolean::class.javaPrimitiveType || it.type == Boolean::class.javaObjectType }
        .toList()
    if (candidates.isEmpty()) return

    val field = candidates.firstOrNull { it.name == "a" } ?: candidates.first()
    field.isAccessible = true
    field.set(this, true)
}

private fun readObjectFieldOrNull(target: Any?, name: String): Any? =
    target?.let { runCatching { XposedHelpers.getObjectField(it, name) }.getOrNull() }

private fun isPremiumUpsellItem(item: Any, itemInterface: Class<*>, resIdField: Field): Boolean {
    if (!itemInterface.isInstance(item)) return false
    val resId = runCatching {
        XposedHelpers.getObjectField(item, resIdField.name) as String
    }.getOrNull() ?: return false
    return resId.startsWith("premium_destination_")
}