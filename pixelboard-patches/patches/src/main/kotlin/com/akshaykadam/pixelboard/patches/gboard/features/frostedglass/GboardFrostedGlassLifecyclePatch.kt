package com.akshaykadam.pixelboard.patches.gboard.features.frostedglass

import com.akshaykadam.pixelboard.patches.shared.addInstructions
import com.akshaykadam.pixelboard.patches.shared.bytecodePatch
import com.akshaykadam.pixelboard.patches.shared.MutableMethod
import com.akshaykadam.pixelboard.patches.shared.toMutable
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.akshaykadam.pixelboard.patches.gboard.shared.generated.GboardVersionBindings
import com.akshaykadam.pixelboard.patches.gboard.shared.applyVoidExitLifecycleDelegate
import com.akshaykadam.pixelboard.patches.gboard.shared.GboardFieldTarget
import com.akshaykadam.pixelboard.patches.gboard.shared.GboardMethodTarget
import com.akshaykadam.pixelboard.patches.gboard.shared.findMutableMethodOrNull
import com.akshaykadam.pixelboard.patches.gboard.shared.findMutableMethodOrThrow
import com.akshaykadam.pixelboard.patches.gboard.shared.gboardPatchesExtensionCarrierPatch
import com.akshaykadam.pixelboard.patches.gboard.shared.isMethodReference
import com.akshaykadam.pixelboard.patches.gboard.shared.methodCallIndices
import com.akshaykadam.pixelboard.patches.gboard.shared.mutableClass
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallEmitter
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallId
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD_1883

internal val gboardFrostedGlassLifecyclePatch = bytecodePatch(description = "Add the Frosted Glass runtime delegate to the Gboard IME window lifecycle.") {
    compatibleWith(COMPATIBILITY_GBOARD_1883)
    dependsOn(gboardPatchesExtensionCarrierPatch)
    execute {
        // Resolve admitted bindings only when this contribution executes. A sparse build
        // must still be able to load the patch class when Frosted Glass is unselected.
        // BOS: the generated bindings name the Gboard 18.8.3 obfuscated classes
        // (Lpki/Lrvz/Lrvy). In 18.8.4 they moved to Lpkl/Lrwb/Lrwa with the
        // same method/field shapes, so fall back to the 18.8.4 targets when
        // the 18.8.3 lifecycle class is absent instead of failing patching.
        val shown1883 = findMutableMethodOrNull(GboardVersionBindings.frostedShown)
        val use1884 = shown1883 == null
        val onConfigureWindow = if (use1884) FROSTED_CONFIGURE_1884
            else GboardVersionBindings.frostedConfigure
        val onWindowHidden = if (use1884) FROSTED_HIDDEN_1884
            else GboardVersionBindings.frostedHidden
        val navParamsConstructor = if (use1884) FROSTED_NAV_PARAMS_CONSTRUCTOR_1884
            else GboardVersionBindings.frostedNavParamsConstructor
        val modelType = navParamsConstructor.ownerDescriptor
        val applyNavBar = if (use1884) FROSTED_NAV_APPLY_1884
            else GboardVersionBindings.frostedNavApply
        val navFields = if (use1884) FROSTED_NAV_FIELDS_1884 else listOf(
            GboardVersionBindings.frostedNavColor, GboardVersionBindings.frostedNavDivider,
            GboardVersionBindings.frostedNavBody, GboardVersionBindings.frostedNavHeader,
            GboardVersionBindings.frostedNavLight,
        )
        val onWindowShown = shown1883 ?: findMutableMethodOrThrow(FROSTED_SHOWN_1884)
        onWindowShown.addInstructions(0, RuntimeCallEmitter.invoke(RuntimeCallId.FROSTED_GLASS_RUNTIME_ON_INPUT_VIEW_STARTED, "p0 .. p0"))
        findMutableMethodOrThrow(onWindowHidden).applyVoidExitLifecycleDelegate(RuntimeCallId.FROSTED_GLASS_RUNTIME_ON_INPUT_WINDOW_HIDDEN, "p0")
        val configure = findMutableMethodOrThrow(onConfigureWindow)
        val patched = configure.applyFrostedGlassConfigureDelegate()
        if (patched !== configure) {
            val methods = mutableClass(onConfigureWindow.ownerDescriptor).methods
            check(methods.remove(configure) && methods.add(patched)) {
                "Could not replace expanded $FROSTED_CONFIGURE_DESCRIPTOR"
            }
        }
        val nav = applyNavBar.resolve(this)
        check(nav.accessFlags and AccessFlags.STATIC.value == 0 && nav.returnType == "V"
            && nav.parameterTypes == listOf("Landroid/view/Window;", modelType))
        navParamsConstructor.resolve(this)
        navFields.forEach { binding ->
            val field = binding.resolve(this)
            check(field.accessFlags and AccessFlags.FINAL.value != 0
                && field.accessFlags and AccessFlags.STATIC.value == 0)
        }
        nav.applySeamlessNavBarDelegates(modelType)
    }
}

/** Replaces the applied model at entry and lets the runtime re-style the Window at exit. */
internal fun MutableMethod.applySeamlessNavBarDelegates(
    modelType: String = GboardVersionBindings.frostedNavParamsConstructor.ownerDescriptor,
) {
    val implementation = implementation ?: error("Navigation method has no implementation")
    val instructions = implementation.instructions.toList()
    val entry = RuntimeAbiCatalog.abi(RuntimeCallId.FROSTED_GLASS_RUNTIME_ON_APPLY_NAV_BAR_ENTRY).reference
    if (instructions.any { it.isMethodReference(entry) }) return
    val modelRegister = implementation.registerCount - 1
    check(instructions.any { it.opcode == Opcode.RETURN_VOID }) { "Navigation method has no void exit" }
    check(instructions.none {
        it is OneRegisterInstruction && it.opcode.setsRegister() &&
            (it.registerA == modelRegister || it.opcode.setsWideRegister() && it.registerA + 1 == modelRegister)
    }) { "Navigation model register is overwritten; exit delegate would receive an invalid model" }
    addInstructions(0, navBarEntryDelegate(modelType))
    applyVoidExitLifecycleDelegate(RuntimeCallId.FROSTED_GLASS_RUNTIME_ON_APPLY_NAV_BAR_EXIT, "p2")
}

private fun navBarEntryDelegate(modelType: String) = """
    ${RuntimeCallEmitter.invoke(RuntimeCallId.FROSTED_GLASS_RUNTIME_ON_APPLY_NAV_BAR_ENTRY, "p1, p0, p2")}
    move-result-object p2
    check-cast p2, $modelType
""".trimIndent()

private fun MutableMethod.applyFrostedGlassConfigureDelegate(): MutableMethod {
    val implementation = implementation ?: error("$FROSTED_CONFIGURE_DESCRIPTOR has no implementation")
    if (implementation.registerCount == FROSTED_CONFIGURE_PATCHED_REGISTERS) {
        check(implementation.instructions.count { it.isMethodReference(FROSTED_CONFIGURE_RUNTIME_DESCRIPTOR) } == 1)
        return this
    }
    check(implementation.registerCount == FROSTED_CONFIGURE_STOCK_REGISTERS) {
        "Unexpected register count in $FROSTED_CONFIGURE_DESCRIPTOR: ${implementation.registerCount}"
    }
    val expanded = ImmutableMethod(
        definingClass, name, parameters, returnType, accessFlags, annotations, hiddenApiRestrictions,
        ImmutableMethodImplementation(
            FROSTED_CONFIGURE_PATCHED_REGISTERS,
            implementation.instructions, implementation.tryBlocks, implementation.debugItems,
        ),
    ).toMutable()
    expanded.addInstructions(0, FROSTED_CONFIGURE_ENTRY_COPIES)
    val layoutCalls = expanded.methodCallIndices("Landroid/view/Window;", "setLayout", "V", listOf("I", "I"))
    check(layoutCalls.size == 1) { "Expected exactly one Window.setLayout in $FROSTED_CONFIGURE_DESCRIPTOR" }
    expanded.addInstructions(layoutCalls.single() + 1, FROSTED_CONFIGURE_RUNTIME_DELEGATE)
    return expanded
}

private const val FROSTED_CONFIGURE_STOCK_REGISTERS = 11
private const val FROSTED_CONFIGURE_PATCHED_REGISTERS = 17
private const val FROSTED_CONFIGURE_DESCRIPTOR = "onConfigureWindow(Landroid/view/Window;ZZ)V"

// BOS: Gboard 18.8.4 targets, verified against the 18.8.4 dex:
// IME service Lpki -> Lpkl, nav-bar applier Lrvz -> Lrwb,
// nav-bar params model Lrvy -> Lrwa (fields a..e unchanged).
private val FROSTED_SHOWN_1884 = GboardMethodTarget(
    classType = "Lpkl;", name = "onWindowShown",
    parameterTypes = emptyList(), returnType = "V",
)
private val FROSTED_HIDDEN_1884 = GboardMethodTarget(
    classType = "Lpkl;", name = "onWindowHidden",
    parameterTypes = emptyList(), returnType = "V",
)
private val FROSTED_CONFIGURE_1884 = GboardMethodTarget(
    classType = "Lpkl;", name = "onConfigureWindow",
    parameterTypes = listOf("Landroid/view/Window;", "Z", "Z"), returnType = "V",
)
private val FROSTED_NAV_APPLY_1884 = GboardMethodTarget(
    classType = "Lrwb;", name = "g",
    parameterTypes = listOf("Landroid/view/Window;", "Lrwa;"), returnType = "V",
)
private val FROSTED_NAV_PARAMS_CONSTRUCTOR_1884 = GboardMethodTarget(
    classType = "Lrwa;", name = "<init>",
    parameterTypes = listOf(
        "I", "I", "Lj$/util/OptionalInt;", "Lj$/util/OptionalInt;", "Z",
    ),
    returnType = "V",
)
private val FROSTED_NAV_FIELDS_1884 = listOf(
    GboardFieldTarget(classType = "Lrwa;", name = "a", type = "I"),
    GboardFieldTarget(classType = "Lrwa;", name = "b", type = "I"),
    GboardFieldTarget(classType = "Lrwa;", name = "c", type = "Lj$/util/OptionalInt;"),
    GboardFieldTarget(classType = "Lrwa;", name = "d", type = "Lj$/util/OptionalInt;"),
    GboardFieldTarget(classType = "Lrwa;", name = "e", type = "Z"),
)
private val FROSTED_CONFIGURE_RUNTIME_DESCRIPTOR =
    RuntimeAbiCatalog.abi(RuntimeCallId.FROSTED_GLASS_RUNTIME_AFTER_CONFIGURE_WINDOW).reference
private val FROSTED_CONFIGURE_ENTRY_COPIES = """
    move-object/from16 v7, p0
    move-object/from16 v8, p1
    move/from16 v9, p2
    move/from16 v10, p3
    move/from16 v11, p2
    move/from16 v12, p3
""".trimIndent()
private val FROSTED_CONFIGURE_RUNTIME_DELEGATE =
    RuntimeCallEmitter.invoke(RuntimeCallId.FROSTED_GLASS_RUNTIME_AFTER_CONFIGURE_WINDOW, "p1, v11, v12")
