package app.plantcare.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.Plant
import app.plantcare.PlantViewModel
import app.plantcare.shortName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlantDetailScreen(
    viewModel: PlantViewModel,
    onBack: () -> Unit,
    onEdit: (Plant) -> Unit,
    onAddLike: (Plant) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val busy by viewModel.photoBusy.collectAsStateWithLifecycle()
    val message by viewModel.messages.collectAsStateWithLifecycle()
    val plant = viewModel.findSelected(state.plants, selected)
    val snackbar = remember { SnackbarHostState() }
    val today = LocalDate.now()
    val photoError by viewModel.photoError.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Registered here, not in PhotoSection, so a result still arrives if Android restarted
    // the app while the camera was open (PhotoSection only appears once the plants load).
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        if (ok && uri != null) viewModel.setPhotoForSelected(uri)
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.setPhotoForSelected(uri)
    }
    val openCamera = {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "capture-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        cameraUri = uri
        takePicture.launch(uri)
    }
    val openGallery = {
        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    var confirmDelete by remember { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        if (deleted) return@LaunchedEffect // the list shows this one, with Undo
        val m = message ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(m.text, if (m.undo != null) "Undo" else null, duration = if (m.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
        viewModel.messageShown(m)
        if (result == SnackbarResult.ActionPerformed) m.undo?.invoke()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(plant?.room?.ifBlank { null } ?: "Plant") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Filled.Close, "Close") }
                },
                actions = {
                    if (plant != null) {
                        IconButton(onClick = { onEdit(plant) }) { Icon(Icons.Filled.Edit, "Edit plant") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (plant == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("This plant has been deleted.")
            }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PhotoSection(plant, uploading = plant.id in busy, viewModel, openCamera, openGallery)
            photoError?.let { err ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { viewModel.photoErrorShown() }) { Text("OK") }
                    }
                }
            }

            Text(plant.name, style = MaterialTheme.typography.headlineSmall)
            Column {
                val (waterText, waterColor) = waterStatus(plant, today)
                StatusLine(Icons.Outlined.WaterDrop, waterText, waterColor)
                val (fertText, fertColor) = fertilizerStatus(plant, today)
                StatusLine(Icons.Outlined.Spa, fertText, fertColor)
            }
            CareButtons(plant, today, viewModel)

            HorizontalDivider()
            Column {
                Detail("Room", plant.room.ifBlank { "—" })
                Detail("Last watered", plant.lastWatered?.format(DATE_FMT) ?: "—")
                Detail("Water every", plant.waterIntervalDays?.let { "$it days" } ?: "—")
                if (plant.potDetails.isNotBlank()) Detail("Pot", plant.potDetails)
                if (plant.waterInstructions.isNotBlank()) Detail("Watering", plant.waterInstructions)
                Spacer(Modifier.height(8.dp))
                Detail("Last fertilized", plant.lastFertilized?.format(DATE_FMT) ?: "—")
                plant.fertilizerSchedule.intervalDays?.let {
                    val est = if (plant.fertilizerSchedule.intervalGuessed) " (estimated from instructions)" else ""
                    Detail("Fertilize every", "$it days$est")
                }
                if (plant.fertilizerInstructions.isNotBlank()) Detail("Fertilizing", plant.fertilizerInstructions)
            }
            OutlinedButton(onClick = { onAddLike(plant) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("New plant like this")
            }
            TextButton(
                onClick = { confirmDelete = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Delete plant")
            }
            if (confirmDelete) {
                AlertDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = { Text("Delete ${plant.name.shortName()}?") },
                    text = { Text("This removes the plant, its care details and its photo.") },
                    confirmButton = {
                        TextButton(onClick = { confirmDelete = false; deleted = true; onBack(); viewModel.deletePlant(plant) }) { Text("Delete") }
                    },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
                )
            }
        }
    }
}

@Composable
private fun PhotoSection(
    plant: Plant,
    uploading: Boolean,
    viewModel: PlantViewModel,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
) {
    var confirmRemove by remember { mutableStateOf(false) }

    val fileId = plant.photoFileId
    var bitmap by remember(fileId) { mutableStateOf<ImageBitmap?>(null) }
    var loadError by remember(fileId) { mutableStateOf<String?>(null) }
    LaunchedEffect(fileId) {
        if (fileId == null) return@LaunchedEffect
        try {
            val bytes = viewModel.loadPhoto(fileId)
            bitmap = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
            if (bitmap == null) loadError = "Couldn't read the photo"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: e.toString()
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val img = bitmap
        when {
            img != null -> Image(
                img,
                contentDescription = "Photo of ${plant.name}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            )
            fileId != null && loadError == null -> Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f), Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> Column(
                Modifier.fillMaxWidth().aspectRatio(4f / 3f).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    loadError?.let { "Couldn't load the photo: $it" } ?: "No photo yet",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (uploading) {
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(8.dp))
                    Text("Saving…", color = MaterialTheme.colorScheme.inverseOnSurface)
                }
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(
            enabled = !uploading,
            onClick = onCamera,
        ) {
            Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Camera")
        }
        OutlinedButton(
            enabled = !uploading,
            onClick = onGallery,
        ) {
            Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Gallery")
        }
        if (plant.photo.isNotBlank()) {
            TextButton(enabled = !uploading, onClick = { confirmRemove = true }) { Text("Remove") }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove photo?") },
            text = { Text("It will be removed from this plant.") },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; viewModel.removePhoto(plant) }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}
