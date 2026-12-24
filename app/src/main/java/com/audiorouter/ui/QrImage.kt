package com.audiorouter.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.audiorouter.qr.Ecc
import com.audiorouter.qr.QrCode
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/** [text] as a QR code: black on white whatever the theme (scanners need that), with its quiet zone. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier, ecc: Ecc = Ecc.MEDIUM, description: String = "QR code") {
    val matrix = remember(text, ecc) { runCatching { QrCode.encode(text, ecc) }.getOrNull() }
    Canvas(
        modifier
            .aspectRatio(1f)
            .background(Color.White)
            .semantics { contentDescription = description },
    ) {
        if (matrix == null) return@Canvas
        val quiet = 4
        val cell = size.minDimension / (matrix.size + quiet * 2)
        // A hair larger than a cell, so neighbouring modules don't show seams.
        val block = Size(cell + 0.6f, cell + 0.6f)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) drawRect(Color.Black, topLeft = Offset((x + quiet) * cell, (y + quiet) * cell), size = block)
            }
        }
    }
}

/**
 * Scans a QR code with Google Play services' scanner (no camera permission needed: the scanner
 * runs in Play services and only hands back what it read). [onResult] gets null if cancelled.
 */
fun scanQr(context: Context, onResult: (String?) -> Unit, onError: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .enableAutoZoom()
        .build()
    try {
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { onResult(it.rawValue) }
            .addOnCanceledListener { onResult(null) }
            .addOnFailureListener { onError(scanProblem(it)) }
    } catch (e: Exception) {
        onError(scanProblem(e))
    }
}

/** Why scanning didn't work, in plain words (Google's own are for developers), short enough for a toast. */
private fun scanProblem(e: Exception): String = when ((e as? MlKitException)?.errorCode) {
    // Google downloads its scanner the first time an app on this phone asks for it.
    MlKitException.CODE_SCANNER_UNAVAILABLE, MlKitException.UNAVAILABLE -> "Google's scanner isn't ready yet. Try again in a minute."
    MlKitException.CODE_SCANNER_CAMERA_PERMISSION_NOT_GRANTED -> "Google Play services needs the camera permission to scan."
    MlKitException.CODE_SCANNER_GOOGLE_PLAY_SERVICES_VERSION_TOO_OLD -> "To scan, first update Google Play services."
    else -> "The scanner isn't available on this phone."
}
