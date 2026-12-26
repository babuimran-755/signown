package app.signown.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.signown.cv.BitmapSignatureProcessor
import app.signown.cv.BitmapSignatureProcessor.Subject
import app.signown.cv.InkPreset
import app.signown.cv.NoInkFoundException
import app.signown.cv.SignatureCleanup
import app.signown.pdf.NormalizedPlacement
import app.signown.ui.PhotoDraft
import app.signown.ui.components.PlacementBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Crop, tune and check the cleaned result before it is encrypted and saved. */
@Composable
fun PhotoReviewScreen(
    draft: PhotoDraft,
    busy: Boolean,
    onSave: (Bitmap) -> Unit,
    onCancel: () -> Unit,
) {
    val isStamp = draft.subject == Subject.STAMP
    var crop by remember(draft) { mutableStateOf(NormalizedPlacement(0, 0.05f, 0.05f, 0.9f, 0.9f)) }
    var ink by remember(draft) { mutableStateOf(if (isStamp) InkPreset.ORIGINAL else InkPreset.FOUNTAIN_BLUE) }
    var strength by remember(draft) { mutableFloatStateOf(SignatureCleanup.DEFAULT_STRENGTH) }
    var result by remember(draft) { mutableStateOf<Bitmap?>(null) }
    var problem by remember(draft) { mutableStateOf<String?>(null) }

    LaunchedEffect(draft, crop, ink, strength) {
        // Saving must never use a result that belongs to older settings.
        result = null
        delay(200)
        try {
            result = withContext(Dispatchers.Default) {
                BitmapSignatureProcessor.extractTransparentSignature(
                    source = draft.photo.cropTo(crop),
                    inkPreset = ink,
                    strength = strength,
                    subject = draft.subject,
                )
            }
            problem = null
        } catch (err: NoInkFoundException) {
            problem = err.message
        }
    }
    BackHandler(onBack = onCancel)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(if (isStamp) "Check your stamp" else "Check your signature", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Drag the box so only your ${if (isStamp) "stamp" else "signature"} is inside.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .aspectRatio(draft.photo.width.toFloat() / draft.photo.height),
        ) {
            Image(
                draft.photo.asImageBitmap(),
                contentDescription = "Your picture",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            PlacementBox(
                placement = crop,
                ratio = null,
                pageSize = IntSize(constraints.maxWidth, constraints.maxHeight),
                label = "Crop area",
                selected = true,
                onSelect = {},
                onTransform = { crop = it(crop) },
            ) {}
        }

        Text("Ink colour", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InkPreset.entries.forEach { preset ->
                FilterChip(selected = ink == preset, onClick = { ink = preset }, label = { Text(preset.label) })
            }
        }
        Text("Ink strength", style = MaterialTheme.typography.titleSmall)
        Slider(value = strength, onValueChange = { strength = it })

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .background(Color.White, RoundedCornerShape(12.dp))
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = result
            when {
                bitmap != null -> Image(
                    bitmap.asImageBitmap(),
                    contentDescription = "Cleaned result",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                problem != null -> Text(problem.orEmpty(), color = MaterialTheme.colorScheme.error)
                else -> Text("Cleaning…", color = Color(0xFF4B5563))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
            Button(
                onClick = { result?.let(onSave) },
                enabled = result != null && !busy,
                modifier = Modifier.weight(1f),
            ) { Text("Save") }
        }
    }
}

private fun Bitmap.cropTo(area: NormalizedPlacement): Bitmap {
    val x = (area.left * width).toInt().coerceIn(0, width - 1)
    val y = (area.top * height).toInt().coerceIn(0, height - 1)
    return Bitmap.createBitmap(
        this,
        x,
        y,
        (area.width * width).toInt().coerceIn(1, width - x),
        (area.height * height).toInt().coerceIn(1, height - y),
    )
}
