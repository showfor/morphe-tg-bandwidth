package io.github.showfor.morphe.telegram.bandwidth

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import io.github.showfor.morphe.telegram.shared.Constants.COMPATIBILITY_TELEGRAM
import io.github.showfor.morphe.telegram.shared.Constants.COMPATIBILITY_TELEGRAM_WEB
import io.github.showfor.morphe.telegram.shared.Constants.EXTENSION_CLASS_CONTROLLER
import java.util.logging.Logger

@Suppress("unused")
val bidirectionalBandwidthPatch = patch(
    name = "Bidirectional Bandwidth & Preload Control",
    description = "Adds real-time download rate limiting, video pre-buffer cutoff, stop-on-pause, and safe Wi-Fi/manual high-concurrency mode. Disable any third-party speed boost patch when stacking.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_TELEGRAM)
    compatibleWith(COMPATIBILITY_TELEGRAM_WEB)

    extendWith("extensions/tg-bandwidth.mpe")

    execute {
        val log = Logger.getLogger("BidirectionalBandwidthPatch")

        // 1. Initialize BandwidthController in ApplicationLoader.onCreate()
        val appLoaderImplClass = ApplicationLoaderImplFingerprint.classDef
        val superClassType = appLoaderImplClass.superclass
        if (superClassType != null) {
            val onCreate = Fingerprint(
                definingClass = superClassType,
                name = "onCreate",
                parameters = emptyList(),
                returnType = "V",
            ).methodOrNull
            if (onCreate != null) {
                onCreate.addInstructions(
                    0,
                    """
                        invoke-static { p0 }, $EXTENSION_CLASS_CONTROLLER->init(Landroid/content/Context;)V
                    """
                )
                log.info("Hooked ApplicationLoader.onCreate on $superClassType")
            }
        }

        // 2. Resolve FileLoadOperation class & dynamic field references (zero hardcoded obfuscated names!)
        val updateParamsMethod = FileLoadOperationUpdateParamsFingerprint.method
        val fileLoadOpClass = FileLoadOperationUpdateParamsFingerprint.classDef
        val fileLoadOpType = fileLoadOpClass.type

        // Extract fields from updateParams():
        // - downloadChunkSizeBig (int field written with 524288 / 131072)
        // - maxDownloadRequests & maxDownloadRequestsBig (byte fields written with 8 / 4)
        // - maxCdnParts (int field written at end of updateParams)
        val updateInsns = updateParamsMethod.implementation!!.instructions.toList()
        var chunkSizeField: FieldReference? = null
        val byteReqFields = linkedSetOf<FieldReference>()
        var maxCdnPartsField: FieldReference? = null

        for (i in updateInsns.indices) {
            val insn = updateInsns[i]
            if (insn.opcode == Opcode.IPUT && insn is ReferenceInstruction) {
                val ref = insn.reference as FieldReference
                if (ref.definingClass == fileLoadOpType && ref.type == "I") {
                    if (chunkSizeField == null) chunkSizeField = ref
                    maxCdnPartsField = ref
                }
            } else if (insn.opcode == Opcode.IPUT_BYTE && insn is ReferenceInstruction) {
                val ref = insn.reference as FieldReference
                if (ref.definingClass == fileLoadOpType && ref.type == "B") {
                    byteReqFields.add(ref)
                }
            }
        }

        // Extract currentType (int field assigned 33554432 = FileTypeVideo) and totalBytesCount (long field assigned document.size)
        val docCtor = FileLoadOperationDocCtorFingerprint.method
        val ctorInsns = docCtor.implementation!!.instructions.toList()
        var currentTypeField: FieldReference? = null
        var totalBytesField: FieldReference? = null

        for (i in ctorInsns.indices) {
            val insn = ctorInsns[i]
            if (insn is NarrowLiteralInstruction && insn.narrowLiteral == 33554432) {
                // Find the next IPUT to fileLoadOpType of type I within 4 instructions
                for (j in i + 1 until minOf(i + 5, ctorInsns.size)) {
                    val next = ctorInsns[j]
                    if (next.opcode == Opcode.IPUT && next is ReferenceInstruction) {
                        val ref = next.reference as FieldReference
                        if (ref.definingClass == fileLoadOpType && ref.type == "I") {
                            currentTypeField = ref
                            break
                        }
                    }
                }
            }
            if (insn.opcode == Opcode.IGET_WIDE && insn is ReferenceInstruction) {
                val ref = insn.reference as FieldReference
                if (ref.definingClass == "Lorg/telegram/tgnet/TLRPC\$Document;" && ref.name == "size") {
                    for (j in i + 1 until minOf(i + 5, ctorInsns.size)) {
                        val next = ctorInsns[j]
                        if (next.opcode == Opcode.IPUT_WIDE && next is ReferenceInstruction) {
                            val wref = next.reference as FieldReference
                            if (wref.definingClass == fileLoadOpType && wref.type == "J") {
                                totalBytesField = wref
                                break
                            }
                        }
                    }
                }
            }
        }

        // Locate FileStreamLoadOperation (interface type of stream field on FileLoadOperation)
        val streamOpenMethod = FileStreamOpenFingerprint.method
        val streamClass = FileStreamOpenFingerprint.classDef
        val streamInterfaces = streamClass.interfaces.toSet()

        // Find stream field on FileLoadOperation (whose type is one of FileStreamLoadOperation's interfaces)
        val streamFieldOnOp = fileLoadOpClass.fields.firstOrNull { f ->
            streamInterfaces.contains(f.type)
        }

        // Extract currentMaxDownloadRequests (int field read in startDownloadRequest for `max(0, k0 - G0.size())`)
        // and downloadedBytes (long field)
        val startDownloadMethod = FileLoadOperationStartDownloadFingerprint.method
        val startInsns = startDownloadMethod.implementation!!.instructions.toList()
        var currentMaxReqField: FieldReference? = null

        // Pattern in startDownloadRequest: ArrayList.size() followed within a few insns by IGET int field on fileLoadOpType,
        // or SUB_INT where one operand came from IGET on fileLoadOpType
        val igetIntFields = linkedMapOf<Int, FieldReference>()
        for (i in startInsns.indices) {
            val insn = startInsns[i]
            if (insn.opcode == Opcode.IGET && insn is ReferenceInstruction && insn is TwoRegisterInstruction) {
                val ref = insn.reference as FieldReference
                if (ref.definingClass == fileLoadOpType && ref.type == "I") {
                    igetIntFields[insn.registerA] = ref
                }
            }
            if ((insn.opcode == Opcode.IF_LT || insn.opcode == Opcode.SUB_INT || insn.opcode == Opcode.SUB_INT_2ADDR) && i < 120) {
                if (currentMaxReqField == null && igetIntFields.isNotEmpty()) {
                    // Check last IGET int field right before IF_LT / SUB_INT in early guard block
                    val candidate = startInsns.subList(maxOf(0, i - 6), i)
                        .lastOrNull { it.opcode == Opcode.IGET && it is ReferenceInstruction && (it.reference as FieldReference).definingClass == fileLoadOpType && (it.reference as FieldReference).type == "I" }
                    if (candidate != null) {
                        currentMaxReqField = (candidate as ReferenceInstruction).reference as FieldReference
                    }
                }
            }
        }

        // Locate downloadedBytes long field via processRequestResult (where downloadedBytes == requestInfo.offset check happens)
        val processResultMethod = FileLoadOperationProcessResultFingerprint.method
        val procInsns = processResultMethod.implementation!!.instructions.toList()
        var downloadedBytesField: FieldReference? = null
        var limitMoveResultIdx = -1
        var limitReg = -1

        for (i in procInsns.indices) {
            val insn = procInsns[i]
            if (downloadedBytesField == null && i < 50 && insn.opcode == Opcode.IGET_WIDE && insn is ReferenceInstruction) {
                val ref = insn.reference as FieldReference
                if (ref.definingClass == fileLoadOpType && ref.type == "J") {
                    downloadedBytesField = ref
                }
            }
            if (insn is ReferenceInstruction && insn.reference is MethodReference) {
                val mref = insn.reference as MethodReference
                if (mref.definingClass == "Lorg/telegram/tgnet/NativeByteBuffer;" && mref.name == "limit") {
                    val next = procInsns.getOrNull(i + 1)
                    if (next != null && next.opcode == Opcode.MOVE_RESULT && next is OneRegisterInstruction) {
                        limitMoveResultIdx = i + 1
                        limitReg = next.registerA
                    }
                }
            }
        }

        log.info(
            "Resolved FileLoadOperation=$fileLoadOpType start=${startDownloadMethod.name} " +
                "chunk=$chunkSizeField reqBytes=$byteReqFields curType=$currentTypeField " +
                "totalBytes=$totalBytesField curMaxReq=$currentMaxReqField dlBytes=$downloadedBytesField " +
                "streamField=$streamFieldOnOp limitIdx=$limitMoveResultIdx"
        )

        // 3. Hook FileLoadOperation.updateParams() before return-void to adjust chunk size & concurrency
        if (chunkSizeField != null && maxCdnPartsField != null && byteReqFields.isNotEmpty()) {
            val retIdx = updateInsns.indexOfLast { it.opcode == Opcode.RETURN_VOID }
            if (retIdx >= 0) {
                val loadType = if (currentTypeField != null) {
                    "iget v1, p0, ${currentTypeField.definingClass}->${currentTypeField.name}:I"
                } else {
                    "const/4 v1, 0x0"
                }
                val loadHasStream = if (streamFieldOnOp != null) {
                    """
                        iget-object v2, p0, ${streamFieldOnOp.definingClass}->${streamFieldOnOp.name}:${streamFieldOnOp.type}
                        if-eqz v2, :morphe_no_stream_up
                        const/4 v2, 0x1
                        goto :morphe_stream_done_up
                        :morphe_no_stream_up
                        const/4 v2, 0x0
                        :morphe_stream_done_up
                    """.trimIndent()
                } else {
                    "const/4 v2, 0x0"
                }
                val writeByteFields = byteReqFields.joinToString("\n") { f ->
                    "iput-byte v0, p0, ${f.definingClass}->${f.name}:B"
                }
                updateParamsMethod.addInstructions(
                    retIdx,
                    """
                        $loadType
                        $loadHasStream
                        iget v0, p0, ${chunkSizeField.definingClass}->${chunkSizeField.name}:I
                        invoke-static { p0, v0, v1, v2 }, $EXTENSION_CLASS_CONTROLLER->adjustChunkSize(Ljava/lang/Object;IIZ)I
                        move-result v0
                        iput v0, p0, ${chunkSizeField.definingClass}->${chunkSizeField.name}:I
                        const-wide/32 v3, 2097152000
                        int-to-long v5, v0
                        div-long/2addr v3, v5
                        long-to-int v3, v3
                        iput v3, p0, ${maxCdnPartsField.definingClass}->${maxCdnPartsField.name}:I
                        iget-byte v0, p0, ${byteReqFields.first().definingClass}->${byteReqFields.first().name}:B
                        invoke-static { p0, v0, v1, v2 }, $EXTENSION_CLASS_CONTROLLER->adjustMaxDownloadRequests(Ljava/lang/Object;IIZ)I
                        move-result v0
                        int-to-byte v0, v0
                        $writeByteFields
                    """
                )
            }
        }

        // 4. Hook FileLoadOperation.startDownloadRequest(int) at index 0 for pacing, pause cutoff, and concurrency clamping
        val loadTypeStart = if (currentTypeField != null) {
            "iget v2, p0, ${currentTypeField.definingClass}->${currentTypeField.name}:I"
        } else {
            "const/4 v2, 0x0"
        }
        val loadHasStreamStart = if (streamFieldOnOp != null) {
            """
                iget-object v3, p0, ${streamFieldOnOp.definingClass}->${streamFieldOnOp.name}:${streamFieldOnOp.type}
                if-eqz v3, :morphe_no_stream_sd
                const/4 v3, 0x1
                goto :morphe_stream_done_sd
                :morphe_no_stream_sd
                const/4 v3, 0x0
                :morphe_stream_done_sd
            """.trimIndent()
        } else {
            "const/4 v3, 0x0"
        }
        val loadDlBytes = if (downloadedBytesField != null) {
            "iget-wide v4, p0, ${downloadedBytesField.definingClass}->${downloadedBytesField.name}:J"
        } else {
            "const-wide/16 v4, 0x0"
        }
        val loadTotalBytes = if (totalBytesField != null) {
            "iget-wide v6, p0, ${totalBytesField.definingClass}->${totalBytesField.name}:J"
        } else {
            "const-wide/16 v6, 0x0"
        }
        val clampCurMaxReq = if (currentMaxReqField != null) {
            """
                iget v0, p0, ${currentMaxReqField.definingClass}->${currentMaxReqField.name}:I
                invoke-static { p0, v0, v2, v3 }, $EXTENSION_CLASS_CONTROLLER->adjustMaxDownloadRequests(Ljava/lang/Object;IIZ)I
                move-result v0
                iput v0, p0, ${currentMaxReqField.definingClass}->${currentMaxReqField.name}:I
            """.trimIndent()
        } else {
            ""
        }

        // Note: startDownloadRequest has large register count; use invoke-static/range with low registers v0..v7.
        // We place this at index 0 before any locals are initialized, so v0..v7 are completely free!
        val firstInsn = startDownloadMethod.getInstruction(0)
        startDownloadMethod.addInstructions(
            0,
            """
                move-object v0, p0
                const-string v1, "${startDownloadMethod.name}"
                $loadTypeStart
                $loadHasStreamStart
                $clampCurMaxReq
                $loadDlBytes
                $loadTotalBytes
                invoke-static/range { v0 .. v7 }, $EXTENSION_CLASS_CONTROLLER->shouldDeferStart(Ljava/lang/Object;Ljava/lang/String;IZJJ)Z
                move-result v0
                if-eqz v0, :morphe_continue_sd
                return-void
            """,
            ExternalLabel("morphe_continue_sd", firstInsn),
        )

        // 5. Hook FileLoadOperation.processRequestResult after NativeByteBuffer.limit() to record exact received bytes
        if (limitMoveResultIdx >= 0 && limitReg >= 0) {
            processResultMethod.addInstructions(
                limitMoveResultIdx + 1,
                """
                    invoke-static { p0, v$limitReg }, $EXTENSION_CLASS_CONTROLLER->onChunkReceived(Ljava/lang/Object;I)V
                """
            )
        }

        // 6. Hook FileStreamLoadOperation (open / read / close) to track live video playhead offset
        val opFieldOnStream = streamClass.fields.firstOrNull { it.type == fileLoadOpType }
        val docFieldOnStream = streamClass.fields.firstOrNull { it.type == "Lorg/telegram/tgnet/TLRPC\$TL_document;" }

        // Find the stream read offset long field (the long field incremented by add-long in read())
        val streamReadMethod = FileStreamReadFingerprint.method
        val readInsns = streamReadMethod.implementation!!.instructions.toList()
        var streamOffsetField: FieldReference? = null
        for (i in readInsns.indices) {
            if (readInsns[i].opcode == Opcode.ADD_LONG || readInsns[i].opcode == Opcode.ADD_LONG_2ADDR) {
                // Look for next IPUT_WIDE to streamClass
                for (j in i + 1 until minOf(i + 4, readInsns.size)) {
                    val next = readInsns[j]
                    if (next.opcode == Opcode.IPUT_WIDE && next is ReferenceInstruction) {
                        val ref = next.reference as FieldReference
                        if (ref.definingClass == streamClass.type && ref.type == "J") {
                            streamOffsetField = ref
                            break
                        }
                    }
                }
                if (streamOffsetField != null) break
            }
        }

        if (opFieldOnStream != null && docFieldOnStream != null && streamOffsetField != null) {
            val openInsns = streamOpenMethod.implementation!!.instructions.toList()
            val openRetIdx = openInsns.indexOfLast { it.opcode == Opcode.RETURN_WIDE }
            if (openRetIdx >= 0) {
                // Use registers free? Safer: inject right before RETURN_WIDE without clobbering return register!
                val retInsn = openInsns[openRetIdx] as OneRegisterInstruction
                val retReg = retInsn.registerA
                // Pick safe scratch regs only if open has >= 8 regs; even safer: call helper right after `this.a = ...` or before return using only non-retReg registers!
                val totalRegs = streamOpenMethod.implementation!!.registerCount
                val paramRegs = 2 // p0, p1
                val localRegs = totalRegs - paramRegs
                // Find 6 consecutive local registers not overlapping retReg..retReg+1
                var base = 0
                while (base + 5 < localRegs && (base <= retReg + 1 && base + 5 >= retReg)) {
                    base++
                }
                if (base + 5 < localRegs) {
                    val r0 = base
                    val r1 = base + 1
                    val r3 = base + 3
                    val r4 = base + 4
                    val r5 = base + 5
                    streamOpenMethod.addInstructions(
                        openRetIdx,
                        """
                            iget-object v$r0, p0, ${opFieldOnStream.definingClass}->${opFieldOnStream.name}:${opFieldOnStream.type}
                            iget-object v$r3, p0, ${docFieldOnStream.definingClass}->${docFieldOnStream.name}:${docFieldOnStream.type}
                            iget-wide v$r1, v$r3, Lorg/telegram/tgnet/TLRPC${'$'}Document;->size:J
                            iget-object v$r3, v$r3, Lorg/telegram/tgnet/TLRPC${'$'}Document;->mime_type:Ljava/lang/String;
                            iget-wide v$r4, p0, ${streamOffsetField.definingClass}->${streamOffsetField.name}:J
                            invoke-static/range { v$r0 .. v$r5 }, $EXTENSION_CLASS_CONTROLLER->onStreamOpen(Ljava/lang/Object;JLjava/lang/String;J)V
                        """
                    )
                }
            }

            // In read(), right after the IPUT_WIDE that updates streamOffsetField, notify onStreamRead(op, offset)
            val readUpdateIdx = readInsns.indexOfFirst {
                it.opcode == Opcode.IPUT_WIDE && it is ReferenceInstruction && (it.reference as FieldReference) == streamOffsetField
            }
            if (readUpdateIdx >= 0) {
                val putInsn = readInsns[readUpdateIdx] as TwoRegisterInstruction
                val offReg = putInsn.registerA
                // Find 1 scratch reg not overlapping offReg..offReg+1 and not clobbering return value:
                // Actually let's inject right after IPUT_WIDE using a free register? Look at read() lines 434-440:
                // long j5 = i11; this.h += j5; this.c -= j5; this.d += j5; b(i11); return i11;
                // Wait: safer to inject right at entry of read() (index 0) where ALL local registers v0..v2 are 100% free!
                streamReadMethod.addInstructions(
                    0,
                    """
                        iget-object v0, p0, ${opFieldOnStream.definingClass}->${opFieldOnStream.name}:${opFieldOnStream.type}
                        iget-wide v1, p0, ${streamOffsetField.definingClass}->${streamOffsetField.name}:J
                        invoke-static { v0, v1, v2 }, $EXTENSION_CLASS_CONTROLLER->onStreamRead(Ljava/lang/Object;J)V
                    """
                )
            }

            // In close(), at index 0 notify onStreamClose(op)
            val streamCloseMethod = FileStreamCloseFingerprint.method
            streamCloseMethod.addInstructions(
                0,
                """
                    iget-object v0, p0, ${opFieldOnStream.definingClass}->${opFieldOnStream.name}:${opFieldOnStream.type}
                    invoke-static { v0 }, $EXTENSION_CLASS_CONTROLLER->onStreamClose(Ljava/lang/Object;)V
                """
            )
            log.info("Hooked FileStreamLoadOperation=${streamClass.type} op=$opFieldOnStream offset=$streamOffsetField")
        }

        // 7. Hook DefaultLoadControl.shouldContinueLoading(...) to cap ExoPlayer buffer & report live buffered seconds to HUD
        val media3Match = DefaultLoadControlMedia3Fingerprint.methodOrNull
        if (media3Match != null) {
            val insns = media3Match.implementation!!.instructions.toList()
            val paramType = media3Match.parameters.first().type
            // Find the long field on LoadControl.Parameters (k66.d = bufferedDurationUs) read via IGET_WIDE near literal 500000L
            var bufferedUsField: FieldReference? = null
            for (i in insns.indices) {
                val insn = insns[i]
                if (insn is WideLiteralInstruction && insn.wideLiteral == 500000L) {
                    // Search nearby instructions for IGET_WIDE on paramType
                    for (j in maxOf(0, i - 6) until minOf(insns.size, i + 10)) {
                        val near = insns[j]
                        if (near.opcode == Opcode.IGET_WIDE && near is ReferenceInstruction) {
                            val ref = near.reference as FieldReference
                            if (ref.definingClass == paramType && ref.type == "J") {
                                bufferedUsField = ref
                                break
                            }
                        }
                    }
                    if (bufferedUsField != null) break
                }
            }
            if (bufferedUsField != null) {
                val startInsn = media3Match.getInstruction(0)
                media3Match.addInstructions(
                    0,
                    """
                        iget-wide v0, p1, ${bufferedUsField.definingClass}->${bufferedUsField.name}:J
                        invoke-static { v0, v1 }, $EXTENSION_CLASS_CONTROLLER->allowExoContinueLoading(J)Z
                        move-result v0
                        if-nez v0, :morphe_allow_exo
                        const/4 v0, 0x0
                        return v0
                    """,
                    ExternalLabel("morphe_allow_exo", startInsn),
                )
                log.info("Hooked Media3 DefaultLoadControl=${media3Match.definingClass}.${media3Match.name} bufferedField=$bufferedUsField")
            }
        } else {
            val exo2Match = DefaultLoadControlExo2Fingerprint.methodOrNull
            if (exo2Match != null) {
                // shouldContinueLoading(long playbackPositionUs, long bufferedDurationUs, float playbackSpeed)
                // p1/p2 = playbackPositionUs, p3/p4 = bufferedDurationUs
                val startInsn = exo2Match.getInstruction(0)
                exo2Match.addInstructions(
                    0,
                    """
                        invoke-static { p3, p4 }, $EXTENSION_CLASS_CONTROLLER->allowExoContinueLoading(J)Z
                        move-result v0
                        if-nez v0, :morphe_allow_exo2
                        const/4 v0, 0x0
                        return v0
                    """,
                    ExternalLabel("morphe_allow_exo2", startInsn),
                )
                log.info("Hooked ExoPlayer2 DefaultLoadControl=${exo2Match.definingClass}.${exo2Match.name}")
            }
        }
    }
}
