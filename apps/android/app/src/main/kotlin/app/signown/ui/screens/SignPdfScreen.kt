package app.signown.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.signown.crypto.SignerProfile
import app.signown.cv.StampColor
import app.signown.cv.StampDesign
import app.signown.cv.StampRenderer
import app.signown.pdf.AutoPlacement
import app.signown.pdf.ElementKind
import app.signown.pdf.NormalizedPlacement
import app.signown.pdf.PlacementMath
import app.signown.pdf.SpotKind
import app.signown.ui.OpenedPdf
import app.signown.ui.SignOwnUiState
import app.signown.ui.SignedPdf
import app.signown.ui.SigningPlan
import app.signown.ui.components.PlacementBox
import app.signown.ui.todayText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

private val approvalPresets = listOf("Approved", "Verified", "Checked", "Certified true copy")
private const val MAX_SUGGESTIONS = 8

@Composable
fun SignPdfScreen(
    state: SignOwnUiState,
    onOpenPdf: (Uri) -> Unit,
    onSign: (SigningPlan, embedCertificate: Boolean) -> Unit,
    onExport: (Uri) -> Unit,
    onGoToMarks: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpenPdf(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Sign a PDF", style = MaterialTheme.typography.headlineSmall)

        if (state.signature == null && state.stamp == null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("First add your signature. You can add an official stamp too.")
                    Button(onClick = onGoToMarks) { Text("Add signature or stamp") }
                }
            }
            return@Column
        }

        state.signedPdf?.let { SignedCard(it, onExport) }

        OutlinedButton(
            onClick = { picker.launch(arrayOf("application/pdf")) },
            enabled = !state.isBusy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.openedPdf == null) "Pick a PDF" else "Pick a different PDF") }

        val profile = state.profile
        val pdf = state.openedPdf
        if (pdf != null && profile != null) {
            key(pdf) { Arranger(state, profile, pdf, onSign) }
        }
    }
}

@Composable
private fun SignedCard(signed: SignedPdf, onExport: (Uri) -> Unit) {
    val context = LocalContext.current
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) onExport(uri)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(signed.name, style = MaterialTheme.typography.titleMedium)
            Text(
                "Not saved yet: the app keeps only a temporary copy. Editing or re-saving the file in another app breaks its signature.",
                style = MaterialTheme.typography.bodySmall,
            )
            signed.verifyUrl?.let { Text("Public record: $it", style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { save.launch(signed.name) }, modifier = Modifier.weight(1f)) { Text("Save") }
                OutlinedButton(onClick = { share(context, signed.file) }, modifier = Modifier.weight(1f)) {
                    Text("Share")
                }
            }
        }
    }
}

private fun share(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND)
        .setType("application/pdf")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share signed PDF"))
}

/** The page preview with everything on it, plus the controls that change it. */
@Composable
private fun Arranger(
    state: SignOwnUiState,
    profile: SignerProfile,
    pdf: OpenedPdf,
    onSign: (SigningPlan, Boolean) -> Unit,
) {
    var approvalText by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(emptySet<ElementKind>()) }
    var publishQr by remember { mutableStateOf(state.ledgerAvailable) }
    var embedCertificate by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<ElementKind?>(null) }
    val placements = remember { mutableStateMapOf<ElementKind, NormalizedPlacement>() }

    val approval = approvalText.trim()
    val approvalImage = remember(approval, state.stampDesign) {
        if (approval.isEmpty()) null else renderApproval(approval, profile, state.stampDesign)
    }
    val images: Map<ElementKind, Bitmap> = buildMap {
        approvalImage?.let { put(ElementKind.APPROVAL, it) }
        state.signature?.let { put(ElementKind.SIGNATURE, it) }
        state.stamp?.let { put(ElementKind.STAMP, it) }
    } - hidden
    val qrShown = state.ledgerAvailable && publishQr
    val aspects = images.mapValues { (_, bitmap) -> bitmap.width.toFloat() / bitmap.height } +
        if (qrShown) mapOf(ElementKind.QR to 1f) else emptyMap()

    val automatic = remember(pdf, aspects) { AutoPlacement.arrange(pdf.inspection, aspects) }
    var pageIndex by remember {
        mutableIntStateOf(automatic[ElementKind.SIGNATURE]?.pageIndex ?: automatic.values.firstOrNull()?.pageIndex ?: 0)
    }

    fun ratioOf(kind: ElementKind, page: Int): Float =
        PlacementMath.normalizedRatio(aspects.getValue(kind), pdf.inspection.pageAspects[page])

    // What the owner moved wins over the automatic place. If the picture's shape changed since
    // (longer approval text, say), refit it into the same area instead of stretching it.
    fun placementOf(kind: ElementKind): NormalizedPlacement? {
        val moved = placements[kind] ?: return automatic[kind]
        val ratio = ratioOf(kind, moved.pageIndex)
        val unchanged = kotlin.math.abs(moved.width / moved.height - ratio) < ratio * 0.01f
        return if (unchanged) moved else PlacementMath.fitInside(moved, ratio)
    }

    fun placeIn(kind: ElementKind, area: NormalizedPlacement) {
        placements[kind] = PlacementMath.fitInside(area, ratioOf(kind, area.pageIndex))
        pageIndex = area.pageIndex
        selected = kind
    }

    if (pdf.inspection.alreadySigned) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "Someone already signed this PDF digitally. Adding your signature will make theirs show as broken.",
                modifier = Modifier.padding(14.dp),
            )
        }
    }

    Text("Authorization", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = approval.isEmpty(), onClick = { approvalText = "" }, label = { Text("None") })
        approvalPresets.forEach { preset ->
            FilterChip(selected = approval == preset, onClick = { approvalText = preset }, label = { Text(preset) })
        }
    }
    OutlinedTextField(
        value = approvalText,
        onValueChange = { approvalText = it.take(StampDesign.MAX_FIELD_LENGTH) },
        label = { Text("Or your own words") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Text("Place on the page", style = MaterialTheme.typography.titleMedium)
    val suggestions = pdf.inspection.spots.filter { spot ->
        (if (spot.kind == SpotKind.STAMP) ElementKind.STAMP else ElementKind.SIGNATURE) in images
    }.take(MAX_SUGGESTIONS)
    Text(
        if (suggestions.isEmpty()) {
            "No labelled place was found, so check the position. Drag to move, pull the corner dot to resize."
        } else {
            "Placed automatically. Pick another place, or drag to move and pull the corner dot to resize."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (suggestions.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestions.forEach { spot ->
                val kind = if (spot.kind == SpotKind.STAMP) ElementKind.STAMP else ElementKind.SIGNATURE
                SuggestionChip(
                    onClick = { placeIn(kind, spot.placement) },
                    label = { Text("${kind.label}: ${spot.label}, p. ${spot.placement.pageIndex + 1}") },
                )
            }
        }
    }

    val pageCount = pdf.inspection.pageAspects.size
    if (pageCount > 1) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { pageIndex-- }, enabled = pageIndex > 0) { Text("Previous") }
            Text("Page ${pageIndex + 1} of $pageCount")
            TextButton(onClick = { pageIndex++ }, enabled = pageIndex < pageCount - 1) { Text("Next") }
        }
    }

    PagePreview(pdf, pageIndex) { pageSize ->
        for (kind in aspects.keys) {
            val placement = placementOf(kind)?.takeIf { it.pageIndex == pageIndex } ?: continue
            key(kind) {
                PlacementBox(
                    placement = placement,
                    ratio = ratioOf(kind, pageIndex),
                    pageSize = pageSize,
                    label = kind.label,
                    selected = selected == kind,
                    onSelect = { selected = kind },
                    onTransform = { change -> placementOf(kind)?.let { placements[kind] = change(it) } },
                ) {
                    val image = images[kind]
                    if (image != null) {
                        Image(
                            image.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Color(0xE6FFFFFF)), contentAlignment = Alignment.Center) {
                            Text("QR", color = Color(0xFF111827))
                        }
                    }
                }
            }
        }
    }

    // The same actions as dragging, for people who find dragging hard.
    val available = buildSet {
        if (state.signature != null) add(ElementKind.SIGNATURE)
        if (state.stamp != null) add(ElementKind.STAMP)
        if (approvalImage != null) add(ElementKind.APPROVAL)
    }
    available.forEach { kind ->
        ElementRow(
            kind = kind,
            shown = kind !in hidden,
            onThisPage = placementOf(kind).takeIf { kind in aspects }?.pageIndex == pageIndex,
            onShow = { show -> hidden = if (show) hidden - kind else hidden + kind },
            onScale = { step ->
                placementOf(kind)?.let { placements[kind] = PlacementMath.resize(it, step, 0f, ratioOf(kind, it.pageIndex)) }
                selected = kind
            },
            onBringHere = { placementOf(kind)?.let { placeIn(kind, it.copy(pageIndex = pageIndex)) } },
        )
    }

    if (state.ledgerAvailable) {
        SwitchRow(
            title = "Public QR record",
            detail = "Anyone can scan the code and check that the file is unchanged. Only its fingerprint is uploaded, never the PDF.",
            checked = publishQr,
            onChange = { publishQr = it },
        )
        if (publishQr) {
            SwitchRow(
                title = "Embed digital certificate",
                detail = "PDF readers can then detect changes themselves. Asks for your approval twice.",
                checked = embedCertificate,
                onChange = { embedCertificate = it },
            )
        }
    }

    Button(
        onClick = {
            val placed = images.mapNotNull { (kind, bitmap) -> placementOf(kind)?.let { bitmap to it } }
            onSign(
                SigningPlan(
                    images = placed,
                    qrPlacement = if (qrShown) placementOf(ElementKind.QR) else null,
                    reason = signingReason(approval, profile, state.stampDesign),
                ),
                embedCertificate,
            )
        },
        enabled = !state.isBusy && images.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (approval.isEmpty()) "Sign" else "Authorize and sign") }
}

@Composable
private fun PagePreview(
    pdf: OpenedPdf,
    pageIndex: Int,
    elements: @Composable (IntSize) -> Unit,
) {
    val page by produceState<Bitmap?>(null, pdf, pageIndex) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { renderPage(pdf.file, pageIndex) }.getOrNull() }
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .aspectRatio(pdf.inspection.pageAspects[pageIndex])
            .background(Color.White)
            .border(1.dp, Color(0xFFCBD5E1)),
    ) {
        page?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = "Page ${pageIndex + 1}",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        }
        elements(IntSize(constraints.maxWidth, constraints.maxHeight))
    }
}

private fun renderPage(file: File, index: Int): Bitmap =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { renderer ->
            renderer.openPage(index).use { page ->
                val scale = 1600f / max(page.width, page.height)
                val bitmap = Bitmap.createBitmap(
                    max(1, (page.width * scale).toInt()),
                    max(1, (page.height * scale).toInt()),
                    Bitmap.Config.ARGB_8888,
                )
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
    }

@Composable
private fun ElementRow(
    kind: ElementKind,
    shown: Boolean,
    onThisPage: Boolean,
    onShow: (Boolean) -> Unit,
    onScale: (Float) -> Unit,
    onBringHere: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(kind.label, modifier = Modifier.weight(1f))
        if (shown && onThisPage) {
            TextButton(onClick = { onScale(-0.02f) }) { Text("Smaller") }
            TextButton(onClick = { onScale(0.02f) }) { Text("Bigger") }
        } else if (shown) {
            TextButton(onClick = onBringHere) { Text("Move to this page") }
        }
        Switch(checked = shown, onCheckedChange = onShow)
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val ElementKind.label: String
    get() = when (this) {
        ElementKind.SIGNATURE -> "Signature"
        ElementKind.STAMP -> "Stamp"
        ElementKind.APPROVAL -> "Authorization text"
        ElementKind.QR -> "QR code"
    }

private fun renderApproval(title: String, profile: SignerProfile, design: StampDesign?): Bitmap =
    StampRenderer.renderApproval(
        title = title,
        details = listOf(profile.name, design?.designation.orEmpty(), todayText()),
        color = design?.color ?: StampColor.BLACK,
    )

/** Also stored inside the digital signature, so the authorization cannot be altered later. */
private fun signingReason(approval: String, profile: SignerProfile, design: StampDesign?): String {
    val signer = listOf(profile.name, design?.designation.orEmpty(), design?.institution.orEmpty())
        .filter(String::isNotBlank)
        .joinToString(", ")
    return if (approval.isEmpty()) "Signed by $signer" else "$approval by $signer"
}
