package io.github.showfor.morphe.telegram.bandwidth

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import io.github.showfor.morphe.telegram.shared.Constants.COMPATIBILITY_TELEGRAM
import io.github.showfor.morphe.telegram.shared.Constants.COMPATIBILITY_TELEGRAM_WEB
import io.github.showfor.morphe.telegram.shared.Constants.EXTENSION_CLASS_UI
import java.util.logging.Logger

@Suppress("unused")
val settingsPanelPatch = patch(
    name = "Bandwidth Control Settings Panel",
    description = "Adds a non-destructive floating entry inside Telegram's Data & Storage settings to configure cellular/Wi-Fi speed caps, pre-buffer duration, media scope, and presets.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_TELEGRAM)
    compatibleWith(COMPATIBILITY_TELEGRAM_WEB)

    dependsOn(bidirectionalBandwidthPatch)

    execute {
        val log = Logger.getLogger("BandwidthSettingsPanelPatch")
        val method = DataSettingsCreateViewFingerprint.method
        val insns = method.implementation!!.instructions.toList()
        val retIdx = insns.indexOfLast { it.opcode == Opcode.RETURN_OBJECT }
        if (retIdx < 0) {
            error("Could not find return-object in DataSettingsActivity.createView")
        }
        val retReg = (insns[retIdx] as OneRegisterInstruction).registerA
        method.addInstructions(
            retIdx,
            """
                invoke-static { p1, v$retReg }, $EXTENSION_CLASS_UI->attachDataSettingsEntry(Landroid/content/Context;Landroid/view/View;)V
            """
        )
        log.info("Hooked DataSettingsActivity.createView return register v$retReg")
    }
}

@Suppress("unused")
val videoPlayerHudPatch = patch(
    name = "Video Player Real-Time Speed HUD",
    description = "Displays a compact real-time speed and buffer HUD pill inside Telegram's video player with one-tap mode switching (Saver / Freeze Preload / Default / Boost).",
    default = true,
) {
    compatibleWith(COMPATIBILITY_TELEGRAM)
    compatibleWith(COMPATIBILITY_TELEGRAM_WEB)

    dependsOn(bidirectionalBandwidthPatch)

    execute {
        val log = Logger.getLogger("VideoPlayerHudPatch")
        val method = PhotoViewerUpdatePlayerStateFingerprint.method
        val insns = method.implementation!!.instructions.toList()

        // Find the `setKeepScreenOn(Z)V` call to grab the live video View register without hardcoding any obfuscated field name!
        var hookIdx = -1
        var viewReg = -1
        for (i in insns.indices) {
            val insn = insns[i]
            if (insn is ReferenceInstruction && insn.reference is MethodReference) {
                val mref = insn.reference as MethodReference
                if (mref.name == "setKeepScreenOn" && insn is FiveRegisterInstruction) {
                    hookIdx = i
                    viewReg = insn.registerC // receiver of view.setKeepScreenOn(...)
                    break
                }
            }
        }

        if (hookIdx < 0 || viewReg < 0) {
            error("Could not locate setKeepScreenOn receiver in PhotoViewer player state method")
        }

        // PhotoViewer method signature: (int playbackState [p1], boolean playWhenReady [p2])
        // BandwidthUiBridge.onVideoPlayerState(View playerView, boolean playWhenReady, int playbackState)
        method.addInstructions(
            hookIdx + 1,
            """
                invoke-static { v$viewReg, p2, p1 }, $EXTENSION_CLASS_UI->onVideoPlayerState(Landroid/view/View;ZI)V
            """
        )
        log.info("Hooked PhotoViewer.${method.name} at setKeepScreenOn (viewReg=v$viewReg)")
    }
}
