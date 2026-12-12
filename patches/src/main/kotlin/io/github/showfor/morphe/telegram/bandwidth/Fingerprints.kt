package io.github.showfor.morphe.telegram.bandwidth

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.literal
import app.morphe.patcher.methodCall
import app.morphe.patcher.newInstance
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.AccessFlags

object ApplicationLoaderImplFingerprint : Fingerprint(
    definingClass = "Lorg/telegram/messenger/ApplicationLoaderImpl;",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.CONSTRUCTOR),
    parameters = emptyList(),
)

/**
 * Matches FileLoadOperation.updateParams() across R8-obfuscated Telegram builds (12.10.1, 13.4.6, etc.)
 * via its invariant chunk & max-file-size constants: 128 KB (131072), 512 KB (524288), 2000 MB (2097152000L).
 */
object FileLoadOperationUpdateParamsFingerprint : Fingerprint(
    returnType = "V",
    parameters = emptyList(),
    filters = listOf(
        literal(131072),
        literal(524288),
        literal(2097152000L),
    ),
)

/**
 * Matches FileLoadOperation(Object, TLRPC.Document) constructor to locate currentType & totalBytesCount fields.
 */
object FileLoadOperationDocCtorFingerprint : Fingerprint(
    classFingerprint = FileLoadOperationUpdateParamsFingerprint,
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.CONSTRUCTOR),
    parameters = listOf("Ljava/lang/Object;", "Lorg/telegram/tgnet/TLRPC\$Document;"),
)

/**
 * Matches FileLoadOperation.startDownloadRequest(int) in the same class.
 */
object FileLoadOperationStartDownloadFingerprint : Fingerprint(
    classFingerprint = FileLoadOperationUpdateParamsFingerprint,
    returnType = "V",
    parameters = listOf("I"),
    filters = listOf(
        newInstance("Lorg/telegram/tgnet/TLRPC\$TL_upload_getFile;"),
    ),
)

/**
 * Matches FileLoadOperation.processRequestResult(RequestInfo, TLRPC.TL_error).
 */
object FileLoadOperationProcessResultFingerprint : Fingerprint(
    classFingerprint = FileLoadOperationUpdateParamsFingerprint,
    returnType = "Z",
    parameters = listOf("L", "Lorg/telegram/tgnet/TLRPC\$TL_error;"),
    filters = listOf(
        methodCall(
            definingClass = "Lorg/telegram/tgnet/NativeByteBuffer;",
            name = "limit",
        ),
    ),
)

/**
 * Matches FileStreamLoadOperation.open(DataSpec) via its invariant FileLog prefix.
 */
object FileStreamOpenFingerprint : Fingerprint(
    name = "open",
    returnType = "J",
    filters = listOf(
        string("FileStreamLoadOperation "),
    ),
)

object FileStreamReadFingerprint : Fingerprint(
    classFingerprint = FileStreamOpenFingerprint,
    name = "read",
    parameters = listOf("[B", "I", "I"),
    returnType = "I",
)

object FileStreamCloseFingerprint : Fingerprint(
    classFingerprint = FileStreamOpenFingerprint,
    name = "close",
    parameters = emptyList(),
    returnType = "V",
)

/**
 * Matches Media3 DefaultLoadControl.shouldContinueLoading(Parameters) in Telegram 12+/13+.
 */
object DefaultLoadControlMedia3Fingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf("L"),
    filters = listOf(
        literal(500000L),
        string("DefaultLoadControl"),
    ),
)

/**
 * Fallback for legacy ExoPlayer2 DefaultLoadControl.shouldContinueLoading(long, long, float).
 */
object DefaultLoadControlExo2Fingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf("J", "J", "F"),
    filters = listOf(
        literal(500000L),
        string("DefaultLoadControl"),
    ),
)

/**
 * Unobfuscated DataSettingsActivity.createView(Context) -> View.
 */
object DataSettingsCreateViewFingerprint : Fingerprint(
    definingClass = "Lorg/telegram/ui/DataSettingsActivity;",
    name = "createView",
    parameters = listOf("Landroid/content/Context;"),
    returnType = "Landroid/view/View;",
)

/**
 * Unobfuscated PhotoViewer class, method updating video player playback state (int playbackState, boolean playWhenReady).
 */
object PhotoViewerUpdatePlayerStateFingerprint : Fingerprint(
    definingClass = "Lorg/telegram/ui/PhotoViewer;",
    returnType = "V",
    parameters = listOf("I", "Z"),
    filters = listOf(
        methodCall(name = "setKeepScreenOn"),
        literal(128),
    ),
)
