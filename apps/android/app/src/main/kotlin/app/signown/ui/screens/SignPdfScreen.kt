package app.signown.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.signown.pdf.NormalizedPlacement
import app.signown.ui.SignOwnUiState
import java.io.File
import kotlin.math.roundToInt

@Composable
fun SignPdfScreen(
    state: SignOwnUiState,
    onSignPdf: (File, NormalizedPlacement, NormalizedPlacement, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var pickedPdf by remember { mutableStateOf<File?>(null) }
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var embedCms by remember { mutableStateOf(true) }

    // Normalized [0..1] top-left positions on the previewed PDF page
    var sigX by remember { mutableFloatStateOf(0.10f) }
    var sigY by remember { mutableFloatStateOf(0.76f) }
    val sigW = 0.34f
    val sigH = 0.11f

    var qrX by remember { mutableFloatStateOf(0.78f) }
    var qrY by remember { mutableFloatStateOf(0.76f) }
    val qrSize = 0.14f

    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val dest = File(context.cacheDir, "input_selected.pdf")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            pickedPdf = dest
            pageIndex = 0
        }
    }

    DisposableEffect(pickedPdf, pageIndex) {
        val file = pickedPdf
        if (file == null || !file.exists()) {
            pageBitmap = null
            pageCount = 0
            return@DisposableEffect onDispose {}
        }

        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        pageCount = renderer.pageCount
        val safeIdx = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val page = renderer.openPage(safeIdx)
        val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()
        pageBitmap = bmp

        onDispose {
            renderer.close()
            pfd.close()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Sign PDF", style = MaterialTheme.typography.headlineSmall)

        Button(
            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (pickedPdf == null) "Pick PDF Document" else "Change PDF")
        }

        if (!state.hasSavedSignature) {
            Text(
                "Tip: Capture your transparent signature on the Capture tab first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        pageBitmap?.let { bmp ->
            if (pageCount > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }) {
                        Text("Prev")
                    }
                    Text("Page ${pageIndex + 1} / $pageCount")
                    OutlinedButton(onClick = { pageIndex = (pageIndex + 1).coerceAtMost(pageCount - 1) }) {
                        Text("Next")
                    }
                }
            }

            Text(
                "Drag your signature and QR box onto the page:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                    .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(6.dp))
                    .background(Color.White),
            ) {
                val fullW = constraints.maxWidth.toFloat()
                val fullH = constraints.maxHeight.toFloat()

                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "PDF Page",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )

                // Draggable signature stamp overlay
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset((sigX * fullW).roundToInt(), (sigY * fullH).roundToInt())
                        }
                        .size(maxWidth * sigW, maxHeight * sigH)
                        .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                        .background(Color(0x220F766E))
                        .pointerInput(fullW, fullH) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                sigX = (sigX + drag.x / fullW).coerceIn(0f, 1f - sigW)
                                sigY = (sigY + drag.y / fullH).coerceIn(0f, 1f - sigH)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    state.signaturePreview?.let { sigBmp ->
                        Image(
                            bitmap = sigBmp.asImageBitmap(),
                            contentDescription = "Signature stamp",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } ?: Text("SIG", style = MaterialTheme.typography.labelSmall)
                }

                // Draggable QR box overlay
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset((qrX * fullW).roundToInt(), (qrY * fullH).roundToInt())
                        }
                        .size(maxWidth * qrSize)
                        .border(1.5.dp, Color(0xFF111827), RoundedCornerShape(4.dp))
                        .background(Color(0xCCFFFFFF))
                        .pointerInput(fullW, fullH) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                qrX = (qrX + drag.x / fullW).coerceIn(0f, 1f - qrSize)
                                qrY = (qrY + drag.y / fullH).coerceIn(0f, 1f - qrSize)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("QR", style = MaterialTheme.typography.labelMedium)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        "Embed CMS/PAdES signature",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (embedCms) {
                            "Adds ETSI.CAdES.detached /Type /Sig inside PDF (2 fingerprint prompts)."
                        } else {
                            "Uses QR + ledger hash only (1 fingerprint prompt)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = embedCms,
                    onCheckedChange = { embedCms = it },
                )
            }

            Button(
                onClick = {
                    val file = pickedPdf ?: return@Button
                    val qrH = (qrSize * (bmp.width.toFloat() / bmp.height.toFloat())).coerceAtMost(0.45f)
                    val safeQrY = qrY.coerceIn(0f, 1f - qrH)
                    onSignPdf(
                        file,
                        NormalizedPlacement(pageIndex, sigX, sigY, sigW, sigH),
                        NormalizedPlacement(pageIndex, qrX, safeQrY, qrSize, qrH),
                        embedCms,
                    )
                },
                enabled = !state.isBusy && state.hasSavedSignature && state.activeKeyId != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (embedCms) "Confirm & Sign (CMS + Ledger)" else "Confirm with Fingerprint & Sign")
            }
        }

        state.lastSignedPdf?.let { out ->
            Spacer(Modifier.size(4.dp))
            OutlinedButton(
                onClick = {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        out,
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Signed PDF"))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share Signed PDF")
            }
        }
    }
}
