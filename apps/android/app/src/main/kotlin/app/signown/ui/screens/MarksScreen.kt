package app.signown.ui.screens

import android.graphics.Bitmap
import android.graphics.PointF
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.signown.cv.BitmapSignatureProcessor.Subject
import app.signown.cv.InkDrawing
import app.signown.cv.InkPreset
import app.signown.cv.StampColor
import app.signown.cv.StampDesign
import app.signown.cv.StampRenderer
import app.signown.cv.StampShape
import app.signown.ui.SignOwnUiState
import app.signown.ui.components.PictureSourceButtons
import app.signown.ui.todayText
import java.io.File

private enum class Editor { NONE, DRAW, STAMP }

/** Create and manage the signature and the official stamp. */
@Composable
fun MarksScreen(
    state: SignOwnUiState,
    onPicture: (Uri, Subject, File?) -> Unit,
    onCancelPicture: () -> Unit,
    onSaveSignature: (Bitmap) -> Unit,
    onSaveStampImage: (Bitmap) -> Unit,
    onSaveStampDesign: (StampDesign) -> Unit,
    onDeleteSignature: () -> Unit,
    onDeleteStamp: () -> Unit,
    onProblem: (String) -> Unit,
) {
    var editor by rememberSaveable { mutableStateOf(Editor.NONE) }
    val draft = state.photoDraft
    when {
        draft != null -> PhotoReviewScreen(
            draft = draft,
            busy = state.isBusy,
            onSave = if (draft.subject == Subject.STAMP) onSaveStampImage else onSaveSignature,
            onCancel = onCancelPicture,
        )
        editor == Editor.DRAW -> DrawSignature(
            onSave = {
                onSaveSignature(it)
                editor = Editor.NONE
            },
            onCancel = { editor = Editor.NONE },
        )
        editor == Editor.STAMP -> StampDesigner(
            initial = state.stampDesign ?: StampDesign(holderName = state.profile?.name.orEmpty()),
            onSave = {
                onSaveStampDesign(it)
                editor = Editor.NONE
            },
            onCancel = { editor = Editor.NONE },
        )
        else -> Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Signature and stamp", style = MaterialTheme.typography.headlineSmall)
            MarkCard(
                title = "Your signature",
                hint = "Sign on plain white paper with a dark pen, then scan it. Or draw it with your finger.",
                image = state.signature,
                onDelete = onDeleteSignature,
            ) {
                PictureSourceButtons(
                    enabled = !state.isBusy,
                    onPicture = { uri, file -> onPicture(uri, Subject.SIGNATURE, file) },
                    onProblem = onProblem,
                )
                OutlinedButton(onClick = { editor = Editor.DRAW }, modifier = Modifier.fillMaxWidth()) {
                    Text("Draw on screen")
                }
            }
            MarkCard(
                title = "Your official stamp",
                hint = "Design a stamp with your school, name and position, or scan the rubber stamp you already use.",
                image = state.stamp,
                onDelete = onDeleteStamp,
            ) {
                Button(onClick = { editor = Editor.STAMP }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.stampDesign == null) "Design a stamp" else "Edit stamp design")
                }
                PictureSourceButtons(
                    enabled = !state.isBusy,
                    onPicture = { uri, file -> onPicture(uri, Subject.STAMP, file) },
                    onProblem = onProblem,
                )
            }
        }
    }
}

@Composable
private fun MarkCard(
    title: String,
    hint: String,
    image: Bitmap?,
    onDelete: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (image != null) TextButton(onClick = onDelete) { Text("Delete") }
            }
            if (image == null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .background(Color.White, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                ) {
                    Image(
                        image.asImageBitmap(),
                        contentDescription = title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            actions()
        }
    }
}

@Composable
private fun DrawSignature(onSave: (Bitmap) -> Unit, onCancel: () -> Unit) {
    val strokes = remember { mutableStateListOf<List<PointF>>() }
    var ink by rememberSaveable { mutableStateOf(InkPreset.FOUNTAIN_BLUE) }
    val inkRgb = ink.tintRgb ?: 0x111827
    val strokeWidth = with(LocalDensity.current) { 3.dp.toPx() }
    BackHandler(onBack = onCancel)

    // Deliberately not scrollable: scrolling would steal vertical strokes.
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Draw your signature", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InkPreset.entries.filter { it.tintRgb != null }.forEach { preset ->
                FilterChip(selected = ink == preset, onClick = { ink = preset }, label = { Text(preset.label) })
            }
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.White, RoundedCornerShape(12.dp))
                .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        strokes.add(listOf(PointF(down.position.x, down.position.y)))
                        drag(down.id) { change ->
                            change.consume()
                            strokes[strokes.lastIndex] =
                                strokes.last() + PointF(change.position.x, change.position.y)
                        }
                    }
                },
        ) {
            strokes.forEach { stroke ->
                drawPath(
                    InkDrawing.smoothPath(stroke).asComposePath(),
                    color = Color(0xFF000000 or inkRgb.toLong()),
                    style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
            OutlinedButton(
                onClick = { strokes.removeAt(strokes.lastIndex) },
                enabled = strokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("Undo") }
            Button(
                onClick = { onSave(InkDrawing.render(strokes.toList(), strokeWidth, inkRgb)) },
                enabled = strokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("Save") }
        }
    }
}

@Composable
private fun StampDesigner(initial: StampDesign, onSave: (StampDesign) -> Unit, onCancel: () -> Unit) {
    var design by remember { mutableStateOf(initial) }
    val preview = remember(design) { StampRenderer.render(design, todayText()) }
    BackHandler(onBack = onCancel)

    @Composable
    fun field(label: String, value: String, update: (String) -> StampDesign) = OutlinedTextField(
        value = value,
        onValueChange = { design = update(it.take(StampDesign.MAX_FIELD_LENGTH)) },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Design your stamp", style = MaterialTheme.typography.headlineSmall)
        Box(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(Color.White, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Image(
                preview.asImageBitmap(),
                contentDescription = "Stamp preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        field("School or institution", design.institution) { design.copy(institution = it) }
        field("Name", design.holderName) { design.copy(holderName = it) }
        field("Position, e.g. Class Teacher", design.designation) { design.copy(designation = it) }
        field("Employee or registration no. (optional)", design.idNumber) { design.copy(idNumber = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StampShape.entries.forEach { shape ->
                FilterChip(
                    selected = design.shape == shape,
                    onClick = { design = design.copy(shape = shape) },
                    label = { Text(shape.label) },
                )
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StampColor.entries.forEach { color ->
                FilterChip(
                    selected = design.color == color,
                    onClick = { design = design.copy(color = color) },
                    label = { Text(color.label) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Add the date of signing", modifier = Modifier.weight(1f))
            Switch(checked = design.showDate, onCheckedChange = { design = design.copy(showDate = it) })
        }
        Text(
            "SignOwn cannot check that you hold this position. Only use a stamp you are authorised to use.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
            Button(
                onClick = { onSave(design) },
                enabled = design.isComplete,
                modifier = Modifier.weight(1f),
            ) { Text("Save stamp") }
        }
    }
}
