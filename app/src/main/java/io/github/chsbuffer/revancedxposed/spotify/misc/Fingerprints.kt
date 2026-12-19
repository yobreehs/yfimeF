package io.github.chsbuffer.revancedxposed.spotify.misc

import io.github.chsbuffer.revancedxposed.AccessFlags
import io.github.chsbuffer.revancedxposed.Opcode
import io.github.chsbuffer.revancedxposed.RequireAppVersion
import io.github.chsbuffer.revancedxposed.SkipTest
import io.github.chsbuffer.revancedxposed.findClassDirect
import io.github.chsbuffer.revancedxposed.findFieldDirect
import io.github.chsbuffer.revancedxposed.findMethodDirect
import io.github.chsbuffer.revancedxposed.findMethodListDirect
import io.github.chsbuffer.revancedxposed.fingerprint
import io.github.chsbuffer.revancedxposed.parameters
import io.github.chsbuffer.revancedxposed.strings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.enums.UsingType
import org.luckypray.dexkit.result.FieldData
import java.lang.reflect.Modifier

/**
 * Up to 9.2.0 the product state attributes were exposed as a generated protobuf map getter
 * returning `Map<String, AccountAttribute>` (`value_` field on each attribute). 9.2.10 removes
 * the generated getters and instead converts them in `p.ary0.g()` to `Map<String, String>`.
 */
@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val productStateProtoFingerprint = fingerprint {
    returns("Ljava/util/Map;")
    classMatcher { descriptor = "Lcom/spotify/remoteconfig/internal/ProductStateProto;" }
}

@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val attributesMapField =
    findFieldDirect { productStateProtoFingerprint().usingFields.single().field }

/**
 * 9.2.10 replaced the product state map getter with an R8-merged converter that turns the raw
 * protobuf map (`ProductStateProto.a`, a `LinkedHashMap<String, AccountAttribute>`) into the
 * `Map<String, String>` consumed by the player/settings. `p.ary0.g()` is the only reader of
 * `AccountAttribute.b` and uses the `"ValueNotSet"` string, so the fingerprint is tied to that
 * conversion instead of obfuscated class names.
 */
@get:RequireAppVersion(minVersion = "9.2.10.0")
val productStateStringAttributesFingerprint = findMethodDirect {
    findMethod {
        matcher {
            strings("ValueNotSet")
            paramTypes(emptyList())
            addUsingField {
                usingType = UsingType.Read
                declaredClass("com.spotify.remoteconfig.internal.ProductStateProto", StringMatchType.Equals)
                name = "a"
            }
            addUsingField {
                usingType = UsingType.Read
                declaredClass("com.spotify.remoteconfig.internal.AccountAttribute", StringMatchType.Equals)
                name = "b"
            }
        }
    }.single()
}

/**
 * The login screen's dialog host. In 9.2.0 this is `p.a61`; the method referencing the
 * `legacy_error_dialog_login_abroad_restriction` resource is its `a(trp1)` render method.
 * The resource id is the stable anchor, the class name is not. 9.2.10 moved the resource to
 * `0x7f121685` (and the host to `p.w51`), so try both ids in order.
 */
@get:RequireAppVersion(minVersion = "9.2.0.0")
val loginAbroadDialogFingerprint = findMethodDirect {
    val ids = listOf(0x7f1315ec, 0x7f121685)
    ids.firstNotNullOfOrNull { id ->
        runCatching {
            findMethod {
                matcher {
                    usingNumbers(id)
                }
            }.single()
        }.getOrNull()
    } ?: error("Login abroad dialog host not found using any known resource id")
}

/**
 * `a61.b(idf0)` receives the fully built dialog (title/body/buttons) and sets it on the Compose
 * view. Hooking this method lets us recognize the abroad dialog by its localized title and drop
 * only that one, instead of suppressing every error shown by the login screen.
 */
@get:RequireAppVersion(minVersion = "9.2.0.0")
val loginAbroadDialogShowFingerprint = findMethodDirect {
    val host = loginAbroadDialogFingerprint().declaredClass
        ?: error("Login abroad dialog host class not found")
    findMethod {
        matcher {
            declaredClass(host.name)
            name("b")
        }
    }.single()
}

@get:RequireAppVersion(minVersion = "9.2.0.0")
val premiumOfferNavigationFingerprint = findMethodListDirect {
    findClass {
        matcher {
            usingStrings("is_internal_navigation")
        }
    }.flatMap { host ->
        host.findMethod {
            matcher {
                name("a")
                paramCount(3)
            }
        }
    }.filter { method ->
        val types = method.paramTypeNames
        types.size == 3 &&
                types[0].endsWith("String") &&
                types[2].endsWith("Bundle") &&
                types[1] != types[0]
    }
}

@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val buildQueryParametersFingerprint = findMethodDirect {
    findMethod {
        matcher {
            strings("trackRows", "device_type:tablet")
        }
    }.single()
}

/**
 * The Google Assistant player-Context deserializer.
 *
 * Up to ~9.1.86 this was `…playermodels.ContextJsonAdapter.fromJson(JsonReader):Context`.
 * Since ~9.1.90 the class was renamed to `…playermodels.ContextSerializer` and the method to
 * `deserialize`; both still return `com.spotify.player.model.Context`, which the hook
 * post-processes to strip `spotify:station:` URIs. The old opcode-based matcher is kept as a
 * fallback so the patch survives on older app versions too.
 */
val contextFromJsonFingerprint = findMethodDirect {
    runCatching {
        fingerprint {
            returns("Lcom/spotify/player/model/Context;")
            methodMatcher {
                name("deserialize")
                declaredClass(
                    "voiceassistants.playermodels.ContextSerializer", StringMatchType.EndsWith
                )
            }
        }
    }.getOrElse {
        fingerprint {
            opcodes(
                Opcode.INVOKE_STATIC,
                Opcode.MOVE_RESULT_OBJECT,
                Opcode.INVOKE_VIRTUAL,
                Opcode.MOVE_RESULT_OBJECT,
                Opcode.INVOKE_STATIC
            )
            methodMatcher {
                name("fromJson")
                declaredClass(
                    "voiceassistants.playermodels.ContextJsonAdapter", StringMatchType.EndsWith
                )
            }
        }
    }
}

val contextMenuViewModelClass = findClassDirect {
    return@findClassDirect runCatching {
        fingerprint {
            strings("ContextMenuViewModel(header=")
        }
    }.getOrElse {
        fingerprint {
            accessFlags(AccessFlags.CONSTRUCTOR)
            strings("ContextMenuViewModel cannot contain items with duplicate itemResId. id=")
            parameters("L", "Ljava/util/List;", "Z")
        }
    }.declaredClass!!
}

val contextMenuPremiumItemResIdField = findFieldDirect {
    // The ViewModel ctor reads each item's resId directly from a String field.
    val ctor = contextMenuViewModelClass().methods.first { m ->
        m.isConstructor && m.paramTypeNames.contains("java.util.List") && m.usingFields.any {
            it.usingType == org.luckypray.dexkit.result.FieldUsingType.Read &&
                it.field.name == "a" && it.field.typeName == "java.lang.String"
        }
    }
    ctor.usingFields.first { uf ->
        uf.usingType == org.luckypray.dexkit.result.FieldUsingType.Read &&
            uf.field.name == "a" && uf.field.typeName == "java.lang.String"
    }.field
}

val contextMenuItemInterface = findClassDirect {
    contextMenuPremiumItemResIdField().declaredClass!!
}

@SkipTest
fun structureGetSectionsFingerprint(className: String) = fingerprint {
    classMatcher { className(className, StringMatchType.EndsWith) }
    methodMatcher {
        addUsingField {
            usingType = UsingType.Read
            name = "sections_"
        }
    }
}

@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val homeStructureGetSectionsFingerprint =
    structureGetSectionsFingerprint("casita.v1.resolved.HomeStructure")
@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val browseStructureGetSectionsFingerprint =
    structureGetSectionsFingerprint("browsita.v1.resolved.BrowseStructure")

/**
 * Sections of the Now Playing View scroll feed. Each section maps to a card (lyrics, merch, …);
 * a section carrying `IMAGE_BRAND_AD_FIELD_NUMBER` is the embedded ad banner (the row shown
 * under the lyrics card).
 *
 * Unlike Home/Browse, `NpvScrollStructure` also has an `addSection(Section)` method that reads
 * the backing `sections_` field, so the getter is pinned by its return type.
 */
@get:RequireAppVersion(maxVersion = "9.2.0.9999")
val npvScrollStructureGetSectionsFingerprint = findMethodDirect {
    findMethod {
        matcher {
            declaredClass("scrollsita.v1.NpvScrollStructure", StringMatchType.EndsWith)
            addUsingField {
                usingType = UsingType.Read
                name = "sections_"
            }
            paramTypes(emptyList())
        }
    }.first { it.returnTypeName != "void" }
}

/**
 * 9.2.10 R8-inlined protobuf getters and renamed the structure fields:
 * `HomeStructure.a`, `BrowseStructure.a`, `NpvScrollStructure.a` are the `sections_` lists.
 *
 * Rather than hooking the removed structure getter, these fingerprints locate the consumers
 * that turn the structures into UI models:
 * - Home: `p.onl.x(Section)` maps a section to a feature and returns null when it rejects it
 *   (also the path used by `p.mzu.B`, `p.w2s.o` and `p.wt90.invoke`).
 * - Browse: `p.ad81.a(ResolvedBrowse, HashSet, String, int)` builds the Browse mobius model.
 * - NPV: `p.j7j0.apply(Object)` maps the scroll response (wrapping `NpvScrollResponse.b`) and
 *   reads `NpvScrollStructure.a`.
 */
@get:RequireAppVersion(minVersion = "9.2.10.0")
val homeSectionMapperFingerprint = findMethodDirect {
    findMethod {
        matcher {
            strings("Error mapping ", " section to HomeFeatureType")
            parameters("Lcom/spotify/casita/v1/resolved/Section;")
        }
    }.single()
}

@get:RequireAppVersion(minVersion = "9.2.10.0")
val browseSectionMapperFingerprint = findMethodDirect {
    findMethod {
        matcher {
            parameters(
                "Lcom/spotify/browsita/v1/resolved/ResolvedBrowse;",
                "Ljava/util/HashSet;",
                "Ljava/lang/String;",
                "I"
            )
            addUsingField {
                usingType = UsingType.Read
                declaredClass("com.spotify.browsita.v1.resolved.BrowseStructure", StringMatchType.Equals)
                name = "a"
            }
        }
    }.single()
}

@get:RequireAppVersion(minVersion = "9.2.10.0")
val npvScrollSectionMapperFingerprint = findMethodDirect {
    findMethod {
        matcher {
            name("apply")
            parameters("Ljava/lang/Object;")
            addUsingField {
                usingType = UsingType.Read
                declaredClass("com.spotify.scrollsita.v1.NpvScrollStructure", StringMatchType.Equals)
                name = "a"
            }
            addUsingField {
                usingType = UsingType.Read
                declaredClass("com.spotify.scrollsita.v1.NpvScrollResponse", StringMatchType.Equals)
                name = "b"
            }
        }
    }.single()
}

val pendragonJsonFetchMessageRequestFingerprint = findMethodDirect {
    findMethod {
        matcher {
            name("apply")
            addInvoke {
                name("<init>")
                declaredClass("FetchMessageRequest", StringMatchType.EndsWith)
            }
        }
    }.single()
}

val pendragonJsonFetchMessageListRequestFingerprint = findMethodDirect {
    findMethod {
        matcher {
            name("apply")
            addInvoke {
                name("<init>")
                declaredClass("FetchMessageListRequest", StringMatchType.EndsWith)
            }
        }
    }.single()
}

private const val SETTINGS_STATE_SERIAL_NAME = "com.spotify.settings.rxsettings.SettingsState"

/**
 * Locates the boolean field of the settings state class through its generated
 * kotlinx.serialization serializer.
 *
 * The state class is `@Serializable`, so Spotify ships a generated serializer for it: a class
 * that registers the serial name (`com.spotify.settings.rxsettings.SettingsState`) together with
 * every element name (`offline_mode`, `show_unavailable_tracks`, …) in its static initializer and
 * whose `deserialize` method instantiates the (obfuscated) state class from those elements. The
 * element order of the serializer is the constructor parameter order, which in turn is the field
 * declaration order of the state class, so the requested element maps to the field with the same
 * index.
 *
 * This survives obfuscation because serial names are string literals, and it does not depend on
 * the generated Kotlin property references that older app versions also shipped.
 */
private fun DexKitBridge.settingsStateFieldBySerializer(elementName: String): FieldData {
    val serializerClass = findMethod { matcher { strings(elementName) } }
        .mapNotNull { it.declaredClass }
        .distinct()
        .firstOrNull { candidate ->
            candidate.methods.any { method ->
                method.invokes.any { it.isConstructor && it.paramCount >= 10 }
            }
        } ?: error("SettingsState serializer not found")

    val descriptorInit = serializerClass.methods.first { it.usingStrings.contains(elementName) }
    val strings = descriptorInit.usingStrings
    val serialNameIndex = strings.indexOf(SETTINGS_STATE_SERIAL_NAME)
    require(serialNameIndex >= 0) { "Serial name not found in ${serializerClass.descriptor}" }
    val elementIndex = strings.indexOf(elementName) - serialNameIndex - 1
    require(elementIndex >= 0) { "Element $elementName not found in ${serializerClass.descriptor}" }

    val stateConstructor = serializerClass.methods
        .flatMap { it.invokes }
        .filter { it.isConstructor && it.paramCount >= 10 }
        .maxByOrNull { it.paramCount }
        ?: error("SettingsState constructor not found in ${serializerClass.descriptor}")
    val stateClass = stateConstructor.declaredClass
        ?: error("SettingsState class not found in ${stateConstructor.descriptor}")

    val fields = stateClass.fields.filter { !Modifier.isStatic(it.modifiers) }
    val field = fields.getOrNull(elementIndex)
        ?: error("No field #$elementIndex in ${stateClass.descriptor}")
    require(field.typeName == "boolean") {
        "Field ${field.descriptor} for $elementName is not boolean"
    }
    return field
}

/**
 * Legacy lookup through the generated `…showUnavailableTracks` property reference: the property
 * reference class is the one that both mentions the literal `showUnavailableTracks()Z` and has
 * the `get(Object):Object` accessor that reads the field (`cd31.o` on 9.1.90). Those property
 * references disappeared in Spotify 9.1.92.
 */
private fun DexKitBridge.settingsStateFieldByPropertyReference(propertyName: String): FieldData {
    val propertyReferenceCandidates = findMethod {
        matcher { strings("${propertyName}()Z") }
    }.mapNotNull { it.declaredClass }

    val propertyReferenceClass = propertyReferenceCandidates.first { candidate ->
        runCatching {
            fingerprint {
                definingClass(candidate.descriptor)
                returns("Ljava/lang/Object;")
                parameters("Ljava/lang/Object;")
                methodMatcher { name("get") }
            }
        }.isSuccess
    }

    return fingerprint {
        definingClass(propertyReferenceClass.descriptor)
        returns("Ljava/lang/Object;")
        parameters("Ljava/lang/Object;")
        methodMatcher { name("get") }
    }.usingFields.single().field
}

/**
 * The boolean field backing Spotify's own "Show unplayable songs" setting.
 *
 * The setting lives in the (server-synced) settings state
 * `com.spotify.settings.rxsettings.SettingsState` under the key `show_unavailable_tracks`, but
 * that class is obfuscated and its consumers read the field directly.
 */
@get:RequireAppVersion(maxVersion = "9.1.93.9999")
val showUnavailableTracksField = findFieldDirect {
    runCatching { settingsStateFieldBySerializer("show_unavailable_tracks") }
        .recoverCatching { settingsStateFieldByPropertyReference("showUnavailableTracks") }
        .getOrThrow()
}

private const val SETTINGS_STATE_PROTO_CLASS =
    "com.spotify.settings.esperanto.proto.SettingsOuterClass\$SettingsState"

/**
 * The settings state getter for "Show unplayable songs" in Spotify 9.1.94+.
 *
 * The reactive settings state was replaced by the protobuf message
 * `com.spotify.settings.esperanto.proto.SettingsOuterClass$SettingsState`, which keeps the
 * original proto field name `showUnavailableTracks_` (the `show_unavailable_tracks` string is gone
 * from the dex). The app-level settings adapter reads the generated getter — a no-argument method
 * that reads that field and returns a boolean (boxed `Boolean` on 9.1.94, primitive `Z` on 9.2.0).
 *
 * Hooking the getter is safer than writing the field from a constructor: the protobuf parser sets
 * fields directly after construction, so a constructor hook would be overwritten during parsing.
 */
@get:RequireAppVersion(minVersion = "9.1.94.0", maxVersion = "9.2.0.9999")
val showUnavailableTracksProtoGetter = findMethodDirect {
    findMethod {
        matcher {
            declaredClass(SETTINGS_STATE_PROTO_CLASS, StringMatchType.EndsWith)
            addUsingField {
                usingType = UsingType.Read
                name = "showUnavailableTracks_"
            }
            paramTypes(emptyList())
        }
    }.single {
        it.returnTypeName == "boolean" || it.returnTypeName == "java.lang.Boolean"
    }
}

/**
 * 9.2.10 R8 removes the generated protobuf getters for `SettingsState` as well. The boolean
 * setting `show_unavailable_tracks` is still field number 17, renamed to `L0`. It is read by one
 * merged lambda (`p.dpo.invoke`): the lambda's receiver has a case discriminator `a: byte`, and
 * case 28 returns `SettingsState.L0`. The fingerprint anchors on the field access + lambda
 * signature; the hook only rewrites case 28's result to true.
 */
@get:RequireAppVersion(minVersion = "9.2.10.0")
val showUnavailableTracksLambdaFingerprint = findMethodDirect {
    findMethod {
        matcher {
            name("invoke")
            parameters("Ljava/lang/Object;")
            addUsingField {
                usingType = UsingType.Read
                declaredClass(SETTINGS_STATE_PROTO_CLASS, StringMatchType.Equals)
                name = "L0"
            }
        }
    }.single()
}
