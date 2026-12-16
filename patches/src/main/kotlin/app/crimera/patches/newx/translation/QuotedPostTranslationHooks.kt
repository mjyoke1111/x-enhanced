package app.crimera.patches.newx.translation

import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAllOrNull
import app.crimera.patches.newx.models.patchBridge
import app.crimera.patches.newx.models.requireBridge
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.string
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.util.cloneMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val QUOTED_POST_PACKAGE = "Lcom/x/ui/common/post/quote/"
private const val QUOTED_TRANSLATOR_DESCRIPTOR =
    "Lapp/morphe/extension/newx/translation/QuotedPostTranslator;"
private const val QUOTED_OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val QUOTED_STRING_DESCRIPTOR = "Ljava/lang/String;"
private const val QUOTED_COMPOSER_DESCRIPTOR = "Landroidx/compose/runtime/Composer;"

private val QUOTED_MOVE_OBJECT_OPCODES =
    setOf(
        Opcode.MOVE_OBJECT,
        Opcode.MOVE_OBJECT_FROM16,
        Opcode.MOVE_OBJECT_16,
    )

private object QuotedDisplayTextRangeFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/text/",
    name = "toString",
    returnType = QUOTED_STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("DisplayTextRange(startIdx=")),
)

private object QuotedPostEntityListFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/text/",
    name = "toString",
    returnType = QUOTED_STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("PostEntityList(mentions=")),
)

/**
 * Hooks X's shared quoted-post composable right after `startRestartGroup` to translate foreign
 * quoted post text inline and synchronize both `DisplayTextRange` and re-spanned `PostEntityList`.
 */
internal fun patchQuotedPostAutoTranslation() {
    val rangeMatch = QuotedDisplayTextRangeFingerprint.scopedMatchAllOrNull().orEmpty().let { matches ->
        requireExactlyOne("NewX DisplayTextRange model for quoted-post translation", matches)
    }
    val entityListMatch = QuotedPostEntityListFingerprint.scopedMatchAllOrNull().orEmpty().let { matches ->
        requireExactlyOne("NewX PostEntityList model for quoted-post translation", matches)
    }

    val rangeClass = mutableClassDefBy(rangeMatch.originalClassDef.type)
    val entityListDescriptor = entityListMatch.originalClassDef.type
    requirePublicClass(rangeClass.type)
    requirePublicClass(entityListDescriptor)

    val rangeTokens = rangeMatch.originalMethod.flattenToStringTokens()
    val rangeStartField = rangeTokens.requireFieldAfterLabel(
        "DisplayTextRange(startIdx=",
        "I",
        "NewX DisplayTextRange startIdx field",
    )
    val rangeEndField = rangeTokens.requireFieldAfterLabel(
        ", endIdx=",
        "I",
        "NewX DisplayTextRange endIdx field",
    )
    val rangeCtor = requireExactlyOne(
        "NewX DisplayTextRange (II)V primary constructor",
        rangeClass.methods.filter { method ->
            method.name == "<init>" && method.parameterTypes.map(CharSequence::toString) == listOf("I", "I")
        },
    )
    val rangeCtorFields = resolveConstructorParameterFields(rangeCtor, rangeClass.type)
    exposeMethod(rangeCtor.toMethodReference())

    val extensionClass = mutableClassDefBy(QUOTED_TRANSLATOR_DESCRIPTOR)
    val createRange = extensionClass.requireBridge(
        "createDisplayTextRange",
        "II",
        QUOTED_OBJECT_DESCRIPTOR,
    ).withQuotedLocals(extensionClass, 3)
    createRange.patchBridge {
        val startParam = createRange.p0Register
        val endParam = startParam + 1
        newInstance(0, rangeClass.type)
        rangeCtorFields.forEachIndexed { idx, field ->
            val reg = idx + 1
            when (field.toString()) {
                rangeStartField.toString() -> move(reg, startParam, "I")
                rangeEndField.toString() -> move(reg, endParam, "I")
                else -> throw PatchException("Unexpected DisplayTextRange constructor field: $field")
            }
        }
        invokeDirect(rangeCtor.toMethodReference(), 0, 1, 2)
        returnObject(0)
    }

    // Resolve all quoted-post text composables taking (String, DisplayTextRange, PostEntityList, Composer)
    // and hook the unique dispatch composable that routes to the compact/expanded renderers.
    val quoteCandidates =
        Fingerprint(
            definingClass = QUOTED_POST_PACKAGE,
            returnType = "V",
            custom = { method, _ ->
                if (!AccessFlags.STATIC.isSet(method.accessFlags)) return@Fingerprint false
                val params = method.parameterTypes.map(CharSequence::toString)
                val rangeIdx = params.indexOf(rangeClass.type)
                rangeIdx > 0 &&
                    params.contains(entityListDescriptor) &&
                    params.contains(QUOTED_COMPOSER_DESCRIPTOR) &&
                    params.take(rangeIdx).contains(QUOTED_STRING_DESCRIPTOR)
            },
        ).scopedMatchAllOrNull().orEmpty()
    if (quoteCandidates.isEmpty()) {
        throw PatchException("NewX quoted-post composables not found in $QUOTED_POST_PACKAGE")
    }

    val candidateRefs = quoteCandidates.map { it.originalMethod.toMethodReference().toString() }.toSet()
    val dispatchMethod = requireExactlyOne(
        "NewX quoted-post dispatch composable",
        quoteCandidates.filter { candidate ->
            val selfRef = candidate.originalMethod.toMethodReference().toString()
            candidate.originalMethod.implementation?.instructions?.any { ins ->
                ins.opcode in setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE) &&
                    ins.getReference<MethodReference>()?.toString()?.let { called ->
                        called != selfRef && called in candidateRefs
                    } == true
            } == true
        },
    ).method

    hookQuotedPostComposable(dispatchMethod, rangeClass.type, entityListDescriptor)
}

private fun hookQuotedPostComposable(
    method: MutableMethod,
    rangeDescriptor: String,
    entityListDescriptor: String,
) {
    val params = method.parameterTypes.map(CharSequence::toString)
    val rangeParamIndex = requireExactlyOne(
        "NewX quoted-post DisplayTextRange parameter in $method",
        params.withIndex().filter { it.value == rangeDescriptor },
    ).index
    val entityListParamIndex = requireExactlyOne(
        "NewX quoted-post PostEntityList parameter in $method",
        params.withIndex().filter { it.value == entityListDescriptor },
    ).index
    val textParamIndex = requireExactlyOne(
        "NewX quoted-post text String parameter before DisplayTextRange in $method",
        params.withIndex().filter { it.index < rangeParamIndex && it.value == QUOTED_STRING_DESCRIPTOR },
    ).index

    val instructions = method.instructions.toList()
    val startRestartIndex = requireExactlyOne(
        "NewX quoted-post startRestartGroup call in $method",
        instructions.withIndex().filter { (index, instruction) ->
            if (index > 40) return@filter false
            if (instruction.opcode !in setOf(Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_VIRTUAL_RANGE)) return@filter false
            val ref = instruction.getReference<MethodReference>() ?: return@filter false
            ref.definingClass.startsWith("Landroidx/compose/runtime/") &&
                ref.parameterTypes.map(CharSequence::toString) == listOf("I") &&
                ref.returnType == ref.definingClass
        },
    ).index

    val hookIndex =
        if (instructions.getOrNull(startRestartIndex + 1)?.opcode == Opcode.MOVE_RESULT_OBJECT) {
            startRestartIndex + 2
        } else {
            startRestartIndex + 1
        }

    val textReg = method.quotedParameterRegister(textParamIndex)
    val rangeReg = method.quotedParameterRegister(rangeParamIndex)
    val entityListReg = method.quotedParameterRegister(entityListParamIndex)

    // Verify none of the three registers was already copied into a local before startRestartGroup.
    val watchedRegs = setOf(textReg, rangeReg, entityListReg)
    val premoved = (0 until hookIndex).any { idx ->
        val ins = instructions[idx]
        ins.opcode in QUOTED_MOVE_OBJECT_OPCODES &&
            ins is TwoRegisterInstruction &&
            ins.registerB in watchedRegs
    }
    if (premoved) {
        throw PatchException("NewX quoted-post parameter register was copied before startRestartGroup in $method")
    }

    method.insertHook(index = hookIndex, relocateBranchTargets = true) {
        val resultReg = scratchRegister(RegisterLimit.FOUR_BIT)
        val arg1Reg = scratchRegister(RegisterLimit.FOUR_BIT)
        val arg2Reg = scratchRegister(RegisterLimit.FOUR_BIT)

        move(resultReg, textReg, QUOTED_STRING_DESCRIPTOR)
        move(arg1Reg, rangeReg, QUOTED_OBJECT_DESCRIPTOR)
        move(arg2Reg, entityListReg, QUOTED_OBJECT_DESCRIPTOR)
        invokeStatic(
            methodReference(
                "$QUOTED_TRANSLATOR_DESCRIPTOR->translateQuotedPost(" +
                    "$QUOTED_STRING_DESCRIPTOR$QUOTED_OBJECT_DESCRIPTOR$QUOTED_OBJECT_DESCRIPTOR)$QUOTED_OBJECT_DESCRIPTOR",
            ),
            resultReg,
            arg1Reg,
            arg2Reg,
        )
        moveResult(resultReg, QUOTED_OBJECT_DESCRIPTOR)
        ifEqz(resultReg, Target.Original)

        invokeStatic(
            methodReference(
                "$QUOTED_TRANSLATOR_DESCRIPTOR->resultText($QUOTED_OBJECT_DESCRIPTOR)$QUOTED_STRING_DESCRIPTOR",
            ),
            resultReg,
        )
        moveResult(arg1Reg, QUOTED_STRING_DESCRIPTOR)
        move(textReg, arg1Reg, QUOTED_STRING_DESCRIPTOR)

        invokeStatic(
            methodReference(
                "$QUOTED_TRANSLATOR_DESCRIPTOR->resultDisplayTextRange($QUOTED_OBJECT_DESCRIPTOR)$QUOTED_OBJECT_DESCRIPTOR",
            ),
            resultReg,
        )
        moveResult(arg1Reg, QUOTED_OBJECT_DESCRIPTOR)
        checkCast(arg1Reg, rangeDescriptor)
        move(rangeReg, arg1Reg, rangeDescriptor)

        invokeStatic(
            methodReference(
                "$QUOTED_TRANSLATOR_DESCRIPTOR->resultEntityList($QUOTED_OBJECT_DESCRIPTOR)$QUOTED_OBJECT_DESCRIPTOR",
            ),
            resultReg,
        )
        moveResult(arg1Reg, QUOTED_OBJECT_DESCRIPTOR)
        checkCast(arg1Reg, entityListDescriptor)
        move(entityListReg, arg1Reg, entityListDescriptor)
    }
}

private fun MutableMethod.withQuotedLocals(owner: MutableClass, locals: Int): MutableMethod {
    val impl = implementation
        ?: throw PatchException("NewX quoted-post bridge has no implementation: $this")
    val currentLocals = impl.registerCount - numberOfParameterRegisters
    if (currentLocals >= locals) return this
    return cloneMutable(additionalRegisters = locals - currentLocals).also { clone ->
        owner.methods.remove(this)
        owner.methods.add(clone)
    }
}

private fun MutableMethod.quotedParameterRegister(parameterIndex: Int): Int {
    val parameterStart = p0Register + if (AccessFlags.STATIC.isSet(accessFlags)) 0 else 1
    return parameterStart + parameterTypes.take(parameterIndex).sumOf { type ->
        if (type.toString() == "J" || type.toString() == "D") 2 else 1
    }
}
