/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.videowebsitecard

import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.patches.common.isAssignableTo
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.models.fieldForToStringLabel
import app.crimera.patches.newx.models.patchBridge
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXToggle
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

private const val HELPER_CLASS = "Lapp/morphe/extension/newx/misc/VideoWebsiteCardPlayer;"
private const val STRING_DESC = "Ljava/lang/String;"
private const val OBJECT_DESC = "Ljava/lang/Object;"
private const val LIST_DESC = "Ljava/util/List;"

private object CanonicalPostToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(string("CanonicalPost(id=")),
)

private object LegacyCardToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/cards/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("LegacyCard(cardPlatform="),
        string(", cardType="),
        string(", bindings="),
    ),
)

private object CardBindingToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/cards/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("CardBinding(key="),
        string(", value="),
    ),
)

private object UnifiedCardValueToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/cards/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("UnifiedCardValue(rawJson="),
        string(", value="),
        string(", typeName="),
    ),
)

private object MediaComponentToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/cards/unified/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("MediaComponent(media="),
        string(", destination="),
    ),
)

private object UnifiedCardVideoToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/cards/unified/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("Video(mediaVideo="),
        string(", primaryColors="),
    ),
)

private object MediaContentVideoToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/",
    name = "toString",
    returnType = STRING_DESC,
    parameters = emptyList(),
    filters = listOf(
        string("MediaContentVideo(mediaId="),
        string(", sourcePostIdentifier="),
    ),
)

@Suppress("unused")
val nativePlayerForVideoWebsiteCardsPatch =
    patch(
        name = "NewX: Native player for video website cards",
        description =
            "Treats single-video unified cards (e.g. video_website) as standard media tweets " +
                "so they do not launch their linked URL and instead use normal embedded and fullscreen video controls.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        newXToggle(
            id = "newx.post_actions_media.native_player_for_video_website_cards",
            category = Categories.POST_ACTIONS_MEDIA,
            strings = settingStrings("piko_newx_native_player_for_video_website_cards"),
            order = 242,
            defaultValue = false,
        )

        execute {
            // 1. Resolve CanonicalPost fields semantically.
            val postMatch = requireExactlyOne(
                "NewX CanonicalPost toString",
                CanonicalPostToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val postClass = mutableClassDefBy(postMatch.originalClassDef.type)
            val postIdField = postMatch.fieldForToStringLabel("CanonicalPost(id=")
            val mediaField = postMatch.fieldForToStringLabel(", media=")
            val entityListField = postMatch.fieldForToStringLabel(", entityList=")
            val postIdClass = classDefByOrNull(postIdField.type)
                ?: throw PatchException("Missing PostIdentifier class ${postIdField.type}")
            val postIdValueField = requireExactlyOne(
                "NewX PostIdentifier long value field",
                postIdClass.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == "J" },
            )

            val legacyCardMatch = requireExactlyOne(
                "NewX LegacyCard toString",
                LegacyCardToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val legacyCardType = legacyCardMatch.originalClassDef.type
            val legacyCardField = requireExactlyOne(
                "NewX CanonicalPost legacyCard field",
                postClass.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == legacyCardType },
            )
            val legacyCardBindingsField =
                resolveFirstFieldOfTypeAfterLabel(legacyCardMatch.method, legacyCardType, ", bindings=", LIST_DESC)

            // 2. Resolve CardBinding & UnifiedCardValue fields.
            val cardBindingMatch = requireExactlyOne(
                "NewX CardBinding toString",
                CardBindingToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val bindingKeyField = cardBindingMatch.fieldForToStringLabel("CardBinding(key=")
            val bindingValueField = cardBindingMatch.fieldForToStringLabel(", value=")

            val unifiedValueMatch = requireExactlyOne(
                "NewX UnifiedCardValue toString",
                UnifiedCardValueToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val unifiedCardValueField = unifiedValueMatch.fieldForToStringLabel(", value=")
            val unifiedCardTypeNameField = resolveFirstFieldOfTypeAfterLabel(
                unifiedValueMatch.method,
                unifiedValueMatch.originalClassDef.type,
                ", typeName=",
                STRING_DESC,
            )

            // 3. Resolve UnifiedCardData (concrete subclass of UnifiedCardValue.value whose toString()
            //    delegates to an abstract layout class with a single abstract List-returning method).
            val (unifiedCardDataClass, layoutField, layoutComponentsMethod) =
                resolveUnifiedCardDataLayout(unifiedCardValueField.type)

            // 4. Resolve MediaComponent, UnifiedCardVideo, and MediaContentVideo.
            val mediaComponentMatch = requireExactlyOne(
                "NewX MediaComponent toString",
                MediaComponentToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val mediaComponentMediaField = mediaComponentMatch.fieldForToStringLabel("MediaComponent(media=")

            val unifiedVideoMatch = requireExactlyOne(
                "NewX UnifiedCard Video toString",
                UnifiedCardVideoToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val unifiedVideoMediaField = unifiedVideoMatch.fieldForToStringLabel("Video(mediaVideo=")

            val mediaContentVideoMatch = requireExactlyOne(
                "NewX MediaContentVideo toString",
                MediaContentVideoToStringFingerprint.scopedMatchAllOrNull().orEmpty(),
            )
            val sourcePostIdField = mediaContentVideoMatch.fieldForToStringLabel(", sourcePostIdentifier=")
            val videoMediaIdField = resolveFirstFieldOfTypeAfterLabel(
                mediaContentVideoMatch.method,
                mediaContentVideoMatch.originalClassDef.type,
                "MediaContentVideo(mediaId=",
                STRING_DESC,
            )

            val entityListClass = classDefByOrNull(entityListField.type)
                ?: throw PatchException("Missing PostEntityList class ${entityListField.type}")
            val entityListToString = requireExactlyOne(
                "NewX PostEntityList toString in ${entityListClass.type}",
                entityListClass.methods.filter {
                    it.name == "toString" && it.parameterTypes.isEmpty() && it.returnType == STRING_DESC
                },
            )
            val entityListMediaField = resolveFirstFieldOfTypeAfterLabel(
                entityListToString,
                entityListClass.type,
                ", hashtags=",
                LIST_DESC,
            )

            val mediaEntityClasses = mutableListOf<Pair<ClassDef, Method>>()
            classDefForEach { cls ->
                if (!cls.type.startsWith("Lcom/x/models/")) return@classDefForEach
                val toString = requireAtMostOne(
                    "NewX MediaEntity candidate toString in ${cls.type}",
                    cls.methods.filter {
                        it.name == "toString" && it.parameterTypes.isEmpty() && it.returnType == STRING_DESC
                    },
                ) ?: return@classDefForEach
                val insns = toString.implementation?.instructions ?: return@classDefForEach
                val strings = HashSet<String>()
                for (insn in insns) {
                    if (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) {
                        insn.getReference<StringReference>()?.string?.let(strings::add)
                    }
                }
                if (
                    "MediaEntity(id=" in strings &&
                    ", displayUrl=" in strings &&
                    ", expandedUrl=" in strings &&
                    ", url=" in strings
                ) {
                    mediaEntityClasses += cls to toString
                }
            }
            val (mediaEntityClass, mediaEntityToString) = requireExactlyOne(
                "NewX MediaEntity toString",
                mediaEntityClasses,
            )
            val mediaEntityIdField = resolveFirstFieldOfTypeAfterLabel(
                mediaEntityToString,
                mediaEntityClass.type,
                "MediaEntity(id=",
                STRING_DESC,
            )

            // 5. Patch VideoWebsiteCardPlayer.initConfig() to return the resolved runtime Config.
            val configArgs = listOf(
                legacyCardBindingsField.name,
                bindingKeyField.name,
                bindingValueField.name,
                unifiedCardTypeNameField.name,
                unifiedCardValueField.name,
                descriptorToClassName(unifiedCardDataClass.type),
                layoutField.name,
                layoutComponentsMethod.name,
                descriptorToClassName(mediaComponentMatch.originalClassDef.type),
                mediaComponentMediaField.name,
                descriptorToClassName(unifiedVideoMatch.originalClassDef.type),
                unifiedVideoMediaField.name,
                descriptorToClassName(mediaContentVideoMatch.originalClassDef.type),
                sourcePostIdField.name,
                descriptorToClassName(mediaField.type),
                videoMediaIdField.name,
                postIdField.name,
                postIdValueField.name,
                entityListField.name,
                entityListMediaField.name,
                descriptorToClassName(mediaEntityClass.type),
                mediaEntityIdField.name,
            )
            patchInitConfig(configArgs)

            // 6. Hook both base constructors of CanonicalPost right before return-void.
            val baseCtors = postClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.parameterTypes.size >= 40 &&
                    method.instructions.none { insn ->
                        (insn.opcode == Opcode.INVOKE_DIRECT || insn.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                            insn.getReference<MethodReference>()?.let { ref ->
                                ref.definingClass == postClass.type && ref.name == "<init>"
                            } == true
                    }
            }
            if (baseCtors.isEmpty()) {
                throw PatchException("No base constructors found in ${postClass.type}")
            }

            val helperMethodRef = ImmutableMethodReference(
                HELPER_CLASS,
                "promoteUnifiedCardMedia",
                listOf(OBJECT_DESC, OBJECT_DESC, OBJECT_DESC),
                OBJECT_DESC,
            )
            val mediaListDescriptor = mediaField.type

            for (ctor in baseCtors) {
                val thisReg = ctor.p0Register
                // Base constructors have >=40 params and may leave few or zero locals, so pick
                // dead low registers directly right before return-void.
                val receiverReg: Int
                val tmpA: Int
                val tmpB: Int
                when {
                    thisReg > 15 -> {
                        receiverReg = 0
                        tmpA = 1
                        tmpB = 2
                    }
                    thisReg == 0 -> {
                        receiverReg = 0
                        tmpA = 1
                        tmpB = 2
                    }
                    thisReg == 1 -> {
                        receiverReg = 1
                        tmpA = 0
                        tmpB = 2
                    }
                    else -> {
                        receiverReg = thisReg
                        tmpA = 0
                        tmpB = 1
                    }
                }

                val returnIndices = ctor.instructions.indices
                    .filter { ctor.instructions[it].opcode == Opcode.RETURN_VOID }
                    .reversed()

                for (retIdx in returnIndices) {
                    ctor.insertHook(
                        index = retIdx,
                        relocateBranchTargets = true,
                    ) {
                        if (thisReg > 15) {
                            move(receiverReg, thisReg, postClass.type)
                        }
                        iget(tmpA, receiverReg, legacyCardField)
                        ifEqz(tmpA, Target.Original)
                        iget(tmpB, receiverReg, mediaField)
                        invokeStatic(helperMethodRef, tmpB, tmpA, receiverReg)
                        moveResult(tmpA, OBJECT_DESC)
                        ifEqz(tmpA, Target.Original)
                        checkCast(tmpA, mediaListDescriptor)
                        iput(tmpA, receiverReg, mediaField)
                        constInt(tmpA, 0)
                        iput(tmpA, receiverReg, legacyCardField)
                    }
                }
            }
        }
    }

private fun descriptorToClassName(descriptor: String): String =
    descriptor.removePrefix("L").removeSuffix(";").replace('/', '.')

private fun resolveFirstFieldOfTypeAfterLabel(
    toStringMethod: Method,
    ownerType: String,
    label: String,
    expectedType: String,
): FieldReference {
    val insns = toStringMethod.implementation?.instructions?.toList()
        ?: throw PatchException("Missing implementation for $ownerType.toString()")
    val labelIdx = requireExactlyOne(
        "label '$label' in $ownerType.toString()",
        insns.indices.filter { idx ->
            val insn = insns[idx]
            (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) &&
                insn.getReference<StringReference>()?.string == label
        },
    )
    for (idx in (labelIdx + 1) until insns.size) {
        val insn = insns[idx]
        if (insn.opcode != Opcode.IGET_OBJECT) continue
        val ref = insn.getReference<FieldReference>() ?: continue
        if (ref.definingClass == ownerType && isAssignableTo(ref.type, expectedType)) {
            return ref
        }
    }
    throw PatchException("Unable to locate $expectedType field after '$label' in $ownerType.toString()")
}

private data class UnifiedCardLayoutResolution(
    val cardDataClass: ClassDef,
    val layoutField: FieldReference,
    val componentsMethod: MethodReference,
)

private fun resolveUnifiedCardDataLayout(
    baseType: String,
): UnifiedCardLayoutResolution {
    val matches = mutableListOf<UnifiedCardLayoutResolution>()
    classDefForEach { cls ->
        if (cls.superclass != baseType || AccessFlags.ABSTRACT.isSet(cls.accessFlags)) {
            return@classDefForEach
        }
        val toString = requireAtMostOne(
            "NewX UnifiedCardData toString in ${cls.type}",
            cls.methods.filter {
                it.name == "toString" && it.parameterTypes.isEmpty() && it.returnType == STRING_DESC
            },
        ) ?: return@classDefForEach
        val insns = toString.implementation?.instructions?.toList() ?: return@classDefForEach
        // Look for: iget-object p0, p0, layoutField ; invoke-virtual ..., Object->toString() ; move-result-object ; return-object
        var layoutField: FieldReference? = null
        for (insn in insns) {
            if (insn.opcode != Opcode.IGET_OBJECT) continue
            val ref = insn.getReference<FieldReference>() ?: continue
            if (ref.definingClass == cls.type) {
                layoutField = ref
                break
            }
        }
        val resolvedLayoutField = layoutField ?: return@classDefForEach

        val layoutClass = classDefByOrNull(resolvedLayoutField.type) ?: return@classDefForEach
        if (!AccessFlags.ABSTRACT.isSet(layoutClass.accessFlags)) {
            return@classDefForEach
        }
        val listMethods = layoutClass.methods.filter { method ->
            AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
                method.parameterTypes.isEmpty() &&
                isAssignableTo(method.returnType, LIST_DESC)
        }
        if (listMethods.size != 1) return@classDefForEach
        val componentsMethod = requireExactlyOne(
            "NewX UnifiedCardLayout components method in ${layoutClass.type}",
            listMethods,
        )
        matches += UnifiedCardLayoutResolution(cls, resolvedLayoutField, componentsMethod)
    }
    return requireExactlyOne("NewX UnifiedCardData layout", matches)
}

private fun patchInitConfig(args: List<String>) {
    val helperClass = mutableClassDefBy(HELPER_CLASS)
    val initConfig = requireExactlyOne(
        "VideoWebsiteCardPlayer.initConfig",
        helperClass.methods.filter {
            it.name == "initConfig" && it.parameterTypes.isEmpty() && it.returnType == STRING_DESC
        },
    )
    val packed = args.joinToString("|")
    initConfig.patchBridge {
        constString(0, packed)
        returnObject(0)
    }
}
