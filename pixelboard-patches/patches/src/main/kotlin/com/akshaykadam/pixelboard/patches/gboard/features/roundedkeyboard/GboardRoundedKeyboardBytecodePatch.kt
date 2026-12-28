package com.akshaykadam.pixelboard.patches.gboard.features.roundedkeyboard

import com.akshaykadam.pixelboard.patches.shared.addInstructions
import com.akshaykadam.pixelboard.patches.shared.bytecodePatch
import com.akshaykadam.pixelboard.patches.shared.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.akshaykadam.pixelboard.patches.gboard.shared.addInstructionsBeforeReturnOnAllPaths
import com.akshaykadam.pixelboard.patches.gboard.shared.addHelperMethodIfMissing
import com.akshaykadam.pixelboard.patches.gboard.shared.GboardFieldTarget
import com.akshaykadam.pixelboard.patches.gboard.shared.GboardMethodTarget
import com.akshaykadam.pixelboard.patches.gboard.shared.findMutableMethodOrNull
import com.akshaykadam.pixelboard.patches.gboard.shared.findMutableMethodOrThrow
import com.akshaykadam.pixelboard.patches.gboard.shared.generated.GboardVersionBindings
import com.akshaykadam.pixelboard.patches.gboard.shared.gboardPatchesExtensionCarrierPatch
import com.akshaykadam.pixelboard.patches.gboard.shared.isMethodReference
import com.akshaykadam.pixelboard.patches.gboard.shared.isOpcode
import com.akshaykadam.pixelboard.patches.gboard.shared.mutableFieldOrThrow
import com.akshaykadam.pixelboard.patches.gboard.shared.mutableClass
import com.akshaykadam.pixelboard.patches.gboard.shared.returnInstructionIndices
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallEmitter
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallId
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD_1883

private const val APPLY_RADII_HELPER = "bosApplyRoundedKeyboardRadii"
private const val RADII_REFERENCE_RADIUS_HELPER =
    "bosRoundedKeyboardReferenceRadius"
private const val WRAPPER_REFERENCE_RADIUS_HELPER =
    "bosRoundedKeyboardReferenceRadius"
private const val WRAPPER_COPY_WITH_RADII_HELPER =
    "bosRoundedKeyboardCopyWithRadii"

internal val gboardRoundedKeyboardBytecodePatch = bytecodePatch(
    description = "Apply configurable keyboard panel corner radii.",
) {
    compatibleWith(COMPATIBILITY_GBOARD_1883)
    dependsOn(gboardPatchesExtensionCarrierPatch)

    execute {
        // BOS: generated bindings name the Gboard 18.8.3 obfuscated classes
        // (Lrrh/Lrrw/Lruq/Lrtq). In 18.8.4 they moved to Lrrj/Lrry/Lrut/Lrtt
        // with the same shapes; fall back when the 18.8.3 admission class
        // is absent instead of failing patching.
        val use1884 = findMutableMethodOrNull(
            GboardVersionBindings.roundedKeyboardAdmission,
        ) == null
        val admission = if (use1884) ROUNDED_ADMISSION_1884
            else GboardVersionBindings.roundedKeyboardAdmission
        val styleResolver = if (use1884) ROUNDED_STYLE_RESOLVER_1884
            else GboardVersionBindings.roundedKeyboardStyleResolver
        val radiiValuesField = if (use1884) ROUNDED_RADII_VALUES_FIELD_1884
            else GboardVersionBindings.roundedKeyboardRadiiValuesField
        val wrapperRadiiField = if (use1884) ROUNDED_WRAPPER_RADII_FIELD_1884
            else GboardVersionBindings.roundedKeyboardRadiiWrapperRadiiField
        val wrapperFirstField = if (use1884) ROUNDED_WRAPPER_FIRST_FIELD_1884
            else GboardVersionBindings.roundedKeyboardRadiiWrapperFirstParameterField
        val wrapperSecondField = if (use1884) ROUNDED_WRAPPER_SECOND_FIELD_1884
            else GboardVersionBindings.roundedKeyboardRadiiWrapperSecondParameterField
        val radiiConstructor = if (use1884) ROUNDED_RADII_CONSTRUCTOR_1884
            else GboardVersionBindings.roundedKeyboardRadiiConstructor
        val wrapperSimpleConstructor = if (use1884) ROUNDED_WRAPPER_SIMPLE_CONSTRUCTOR_1884
            else GboardVersionBindings.roundedKeyboardRadiiWrapperSimpleConstructor
        val wrapperParameterizedConstructor =
            if (use1884) ROUNDED_WRAPPER_PARAMETERIZED_CONSTRUCTOR_1884
            else GboardVersionBindings.roundedKeyboardRadiiWrapperParameterizedConstructor
        check(admission.returnType == "Z" && admission.parameterTypes ==
            listOf("Landroid/content/Context;")) {
            "Rounded keyboard admission binding has an unexpected prototype"
        }
        check(styleResolver.returnType == "Ljava/util/List;" &&
            styleResolver.parameterTypes ==
            listOf("Ljava/lang/String;", "Ljava/util/List;")) {
            "Rounded keyboard style binding has an unexpected prototype"
        }

        mutableFieldOrThrow(radiiValuesField)
        mutableFieldOrThrow(wrapperRadiiField)
        mutableFieldOrThrow(wrapperFirstField)
        mutableFieldOrThrow(wrapperSecondField)
        radiiConstructor.resolve(this)
        wrapperSimpleConstructor.resolve(this)
        wrapperParameterizedConstructor.resolve(this)

        val radiiType = if (use1884) "Lrut;"
            else GboardVersionBindings.roundedKeyboardRadiiType.descriptor
        val wrapperType = if (use1884) "Lrtt;"
            else GboardVersionBindings.roundedKeyboardRadiiWrapperType.descriptor
        mutableClass(radiiType).addHelperMethodIfMissing(
            name = RADII_REFERENCE_RADIUS_HELPER,
            parameterTypes = emptyList(),
            returnType = "F",
            accessFlags = AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            registerCount = 7,
            body = roundedKeyboardRadiiReferenceRadiusHelperBody(radiiValuesField),
        )
        mutableClass(wrapperType).addHelperMethodIfMissing(
            name = WRAPPER_REFERENCE_RADIUS_HELPER,
            parameterTypes = emptyList(),
            returnType = "F",
            accessFlags = AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            registerCount = 2,
            body = roundedKeyboardWrapperReferenceRadiusHelperBody(radiiType, wrapperRadiiField),
        )
        mutableClass(wrapperType).addHelperMethodIfMissing(
            name = WRAPPER_COPY_WITH_RADII_HELPER,
            parameterTypes = listOf(radiiType),
            returnType = wrapperType,
            accessFlags = AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            registerCount = 6,
            body = roundedKeyboardWrapperCopyWithRadiiHelperBody(
                radiiType, wrapperType, wrapperFirstField, wrapperSecondField,
                wrapperSimpleConstructor, wrapperParameterizedConstructor,
            ),
        )

        findMutableMethodOrThrow(admission).injectRoundedKeyboardAdmission()
        val styleMethod = findMutableMethodOrThrow(styleResolver)
        styleMethod.definingClass.let { owner ->
            check(owner == styleResolver.ownerDescriptor)
            mutableClass(owner).addHelperMethodIfMissing(
                name = APPLY_RADII_HELPER,
                parameterTypes = listOf("[F", "Ljava/util/List;"),
                returnType = "Ljava/util/List;",
                accessFlags = AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
                registerCount = 15,
                body = roundedKeyboardHelperBody(radiiType, radiiConstructor, wrapperType),
            )
        }
        styleMethod.injectRoundedKeyboardStyle()
    }
}

internal fun MutableMethod.injectRoundedKeyboardAdmission() {
    val abi = RuntimeAbiCatalog.abi(
        RuntimeCallId.ROUNDED_KEYBOARD_RUNTIME_APPLY_THEME_ADMISSION,
    )
    val instructions = implementation?.instructions
        ?: error("No instructions in $definingClass->$name")
    val existing = instructions.count { it.isMethodReference(abi.reference) }
    if (existing > 0) {
        check(existing == 1) { "Duplicate rounded keyboard admission delegates" }
        return
    }
    val returns = returnInstructionIndices().filter { instructions[it].isOpcode("RETURN") }
    check(returns.size == 1) {
        "Expected the single rounded keyboard admission return, found ${returns.size}"
    }
    // branches the cached true result straight to the merged return; keep it on the delegate.
    returns.sortedDescending().forEach { index ->
        val register = (instructions[index] as OneRegisterInstruction).registerA
        addInstructionsBeforeReturnOnAllPaths(
            index,
            """
                ${RuntimeCallEmitter.invoke(
                    RuntimeCallId.ROUNDED_KEYBOARD_RUNTIME_APPLY_THEME_ADMISSION,
                    "v$register",
                )}

                move-result v$register
            """.trimIndent(),
        )
    }
}

internal fun MutableMethod.injectRoundedKeyboardStyle() {
    val runtimeAbi = RuntimeAbiCatalog.abi(
        RuntimeCallId.ROUNDED_KEYBOARD_RUNTIME_RESOLVE_EFFECTIVE_RADII_DP,
    )
    val instructions = implementation?.instructions
        ?: error("No instructions in $definingClass->$name")
    val existing = instructions.count { it.isMethodReference(runtimeAbi.reference) }
    if (existing > 0) {
        check(existing == 1) { "Duplicate rounded keyboard style delegates" }
        return
    }
    val returns = returnInstructionIndices().filter { instructions[it].isOpcode("RETURN_OBJECT") }
    check(returns.size == 1) {
        "Expected the single rounded keyboard style return, found ${returns.size}"
    }
    // The cache-hit path branches straight to this return; keep it on the delegate path too.
    returns.sortedDescending().forEach { index ->
        val resultRegister = (instructions[index] as OneRegisterInstruction).registerA
        addInstructionsBeforeReturnOnAllPaths(
            index,
            """
                ${RuntimeCallEmitter.invoke(
                    RuntimeCallId.ROUNDED_KEYBOARD_RUNTIME_RESOLVE_EFFECTIVE_RADII_DP,
                    "p1 .. p1",
                )}

                move-result-object v0

                invoke-static {v0, v$resultRegister}, ${definingClass}->${APPLY_RADII_HELPER}([FLjava/util/List;)Ljava/util/List;

                move-result-object v$resultRegister
            """.trimIndent(),
        )
    }
}

private fun roundedKeyboardHelperBody(
    radiiType: String = GboardVersionBindings.roundedKeyboardRadiiType.descriptor,
    radiiConstructorTarget: GboardMethodTarget =
        GboardVersionBindings.roundedKeyboardRadiiConstructor,
    wrapperType: String = GboardVersionBindings.roundedKeyboardRadiiWrapperType.descriptor,
): String {
    val radiiConstructor = radiiConstructorTarget.reference
    return """
        if-eqz p0, :return_stock
        if-eqz p1, :return_stock

        array-length v0, p0
        const/4 v1, 0x4
        if-ne v0, v1, :return_stock

        invoke-interface {p1}, Ljava/util/List;->size()I
        move-result v1
        const/4 v0, 0x0
        const/4 v2, -0x1
        const/4 v3, 0x0

        :scan_wrapper
        if-ge v0, v1, :wrapper_scanned
        invoke-interface {p1, v0}, Ljava/util/List;->get(I)Ljava/lang/Object;
        move-result-object v4
        instance-of v5, v4, $wrapperType
        if-eqz v5, :scan_next
        if-gez v2, :return_stock
        move v2, v0
        move-object v3, v4

        :scan_next
        add-int/lit8 v0, v0, 0x1
        goto :scan_wrapper

        :wrapper_scanned
        if-ltz v2, :return_stock
        invoke-virtual {v3}, $wrapperType->$WRAPPER_REFERENCE_RADIUS_HELPER()F
        move-result v5
        const/4 v6, 0x0
        cmpl-float v0, v5, v6
        if-lez v0, :return_stock
        const/high16 v6, 0x42000000
        div-float v5, v5, v6

        const/4 v6, 0x0
        aget v9, p0, v6
        mul-float v9, v9, v5
        const/4 v6, 0x1
        aget v10, p0, v6
        mul-float v10, v10, v5
        const/4 v6, 0x2
        aget v11, p0, v6
        mul-float v11, v11, v5
        const/4 v6, 0x3
        aget v12, p0, v6
        mul-float v12, v12, v5
        new-instance v8, $radiiType
        invoke-direct/range {v8 .. v12}, $radiiConstructor

        invoke-virtual {v3, v8}, $wrapperType->$WRAPPER_COPY_WITH_RADII_HELPER($radiiType)$wrapperType
        move-result-object v11
        if-eqz v11, :return_stock

        :copy_list
        new-instance v12, Ljava/util/ArrayList;
        invoke-direct {v12, p1}, Ljava/util/ArrayList;-><init>(Ljava/util/Collection;)V
        invoke-virtual {v12, v2, v11}, Ljava/util/ArrayList;->set(ILjava/lang/Object;)Ljava/lang/Object;
        return-object v12

        :return_stock
        return-object p1
    """.trimIndent()
}

private fun roundedKeyboardRadiiReferenceRadiusHelperBody(
    radiiValuesField: GboardFieldTarget =
        GboardVersionBindings.roundedKeyboardRadiiValuesField,
): String {
    val radiiValues = radiiValuesField.reference
    return """
        iget-object v0, p0, $radiiValues
        if-eqz v0, :return_zero
        array-length v1, v0
        if-lez v1, :return_zero
        const/4 v2, 0x0
        const/4 v3, 0x0

        :scan_radii
        if-ge v2, v1, :radii_scanned
        aget v4, v0, v2
        invoke-static {v4}, Ljava/lang/Float;->isNaN(F)Z
        move-result v5
        if-nez v5, :return_zero
        invoke-static {v4}, Ljava/lang/Float;->isInfinite(F)Z
        move-result v5
        if-nez v5, :return_zero
        cmpl-float v5, v4, v3
        if-lez v5, :scan_next
        move v3, v4

        :scan_next
        add-int/lit8 v2, v2, 0x1
        goto :scan_radii

        :radii_scanned
        return v3

        :return_zero
        const/4 v0, 0x0
        return v0
    """.trimIndent()
}

private fun roundedKeyboardWrapperReferenceRadiusHelperBody(
    radiiType: String = GboardVersionBindings.roundedKeyboardRadiiType.descriptor,
    wrapperRadiiField: GboardFieldTarget =
        GboardVersionBindings.roundedKeyboardRadiiWrapperRadiiField,
): String {
    val wrapperRadii = wrapperRadiiField.reference
    return """
        iget-object v0, p0, $wrapperRadii
        if-eqz v0, :return_zero
        invoke-virtual {v0}, $radiiType->$RADII_REFERENCE_RADIUS_HELPER()F
        move-result v0
        return v0

        :return_zero
        const/4 v0, 0x0
        return v0
    """.trimIndent()
}

private fun roundedKeyboardWrapperCopyWithRadiiHelperBody(
    radiiType: String = GboardVersionBindings.roundedKeyboardRadiiType.descriptor,
    wrapperType: String = GboardVersionBindings.roundedKeyboardRadiiWrapperType.descriptor,
    firstParameterField: GboardFieldTarget =
        GboardVersionBindings.roundedKeyboardRadiiWrapperFirstParameterField,
    secondParameterField: GboardFieldTarget =
        GboardVersionBindings.roundedKeyboardRadiiWrapperSecondParameterField,
    simpleConstructorTarget: GboardMethodTarget =
        GboardVersionBindings.roundedKeyboardRadiiWrapperSimpleConstructor,
    parameterizedConstructorTarget: GboardMethodTarget =
        GboardVersionBindings.roundedKeyboardRadiiWrapperParameterizedConstructor,
): String {
    val firstParameter = firstParameterField.reference
    val secondParameter = secondParameterField.reference
    val simpleConstructor = simpleConstructorTarget.reference
    val parameterizedConstructor = parameterizedConstructorTarget.reference
    return """
        if-eqz p1, :return_null
        iget-object v0, p0, $firstParameter
        iget-object v1, p0, $secondParameter
        if-nez v0, :first_parameter_present
        if-nez v1, :return_null
        new-instance v2, $wrapperType
        invoke-direct {v2, p1}, $simpleConstructor
        return-object v2

        :first_parameter_present
        if-eqz v1, :return_null
        invoke-virtual {v0}, Ljava/lang/Float;->floatValue()F
        move-result v2
        invoke-virtual {v1}, Ljava/lang/Float;->floatValue()F
        move-result v3
        new-instance v0, $wrapperType
        invoke-direct {v0, p1, v2, v3}, $parameterizedConstructor
        return-object v0

        :return_null
        const/4 v0, 0x0
        return-object v0
    """.trimIndent()
}

// BOS: Gboard 18.8.4 targets, verified against the 18.8.4 dex:
// admission Lrrh -> Lrrj, style resolver Lrrw -> Lrry,
// radii Lruq -> Lrut, radii wrapper Lrtq -> Lrtt.
private val ROUNDED_ADMISSION_1884 = GboardMethodTarget(
    classType = "Lrrj;", name = "b",
    parameterTypes = listOf("Landroid/content/Context;"), returnType = "Z",
)
private val ROUNDED_STYLE_RESOLVER_1884 = GboardMethodTarget(
    classType = "Lrry;", name = "b",
    parameterTypes = listOf("Ljava/lang/String;", "Ljava/util/List;"),
    returnType = "Ljava/util/List;",
)
private val ROUNDED_RADII_CONSTRUCTOR_1884 = GboardMethodTarget(
    classType = "Lrut;", name = "<init>",
    parameterTypes = listOf("F", "F", "F", "F"), returnType = "V",
)
private val ROUNDED_WRAPPER_SIMPLE_CONSTRUCTOR_1884 = GboardMethodTarget(
    classType = "Lrtt;", name = "<init>",
    parameterTypes = listOf("Lrut;"), returnType = "V",
)
private val ROUNDED_WRAPPER_PARAMETERIZED_CONSTRUCTOR_1884 = GboardMethodTarget(
    classType = "Lrtt;", name = "<init>",
    parameterTypes = listOf("Lrut;", "F", "F"), returnType = "V",
)
private val ROUNDED_RADII_VALUES_FIELD_1884 = GboardFieldTarget(
    classType = "Lrut;", name = "a", type = "[F",
)
private val ROUNDED_WRAPPER_RADII_FIELD_1884 = GboardFieldTarget(
    classType = "Lrtt;", name = "a", type = "Lrut;",
)
private val ROUNDED_WRAPPER_FIRST_FIELD_1884 = GboardFieldTarget(
    classType = "Lrtt;", name = "b", type = "Ljava/lang/Float;",
)
private val ROUNDED_WRAPPER_SECOND_FIELD_1884 = GboardFieldTarget(
    classType = "Lrtt;", name = "c", type = "Ljava/lang/Float;",
)
