package com.attendcrew.app.ui.debug

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.attendcrew.app.BuildConfig
import com.attendcrew.app.data.local.db.WorkerEntity
import com.attendcrew.app.data.local.db.WorkerRepository
import com.attendcrew.app.ui.camera.FaceAnalyzer
import com.attendcrew.app.ui.camera.FaceOverlay
import com.attendcrew.app.ui.camera.FaceStatus
import com.attendcrew.app.ui.camera.flipHorizontal
import com.attendcrew.app.utils.ml.FaceDetectionResult
import com.attendcrew.app.utils.ml.FaceDetectorHelper
import com.attendcrew.app.utils.ml.FaceEmbeddingManager
import com.attendcrew.app.utils.ml.FaceMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugFaceTestScreen(navController: NavController) {
    if (!BuildConfig.DEBUG) {
        LaunchedEffect(Unit) { navController.popBackStack() }
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var workers by remember { mutableStateOf<List<WorkerEntity>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedWorker by remember { mutableStateOf<WorkerEntity?>(null) }
    var report by remember { mutableStateOf<FaceMatcher.DiagnosticReport?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val all = withContext(Dispatchers.IO) { WorkerRepository(context).getAll() }
        workers = all
            .filter { w ->
                (w.status == null || w.status.equals("active", ignoreCase = true)) &&
                    w.embedding != null &&
                    w.embedding.isNotEmpty()
            }
            .sortedBy { it.fullName }
    }

    if (selectedWorker == null) {
        val filtered = remember(workers, searchQuery) {
            val q = searchQuery.trim().lowercase(Locale.US)
            if (q.isEmpty()) workers
            else workers.filter {
                it.fullName.lowercase(Locale.US).contains(q) ||
                    it.workerId.lowercase(Locale.US).contains(q)
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Face Verification Test (Debug)") },
                    navigationIcon = {
                        IconButton(onClick = { navController.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
            ) {
                Surface(
                    color = Color(0xFFFFF3CD),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Diagnostic dry-run only: does not insert attendance, enqueue outbox events, or call backend APIs.",
                        color = Color(0xFF664D03),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Search active enrolled worker") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (workers.isEmpty()) {
                                "No active enrolled workers found in Room."
                            } else {
                                "No matching enrolled workers."
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(filtered, key = { it.workerId }) { w ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        report = null
                                        selectedWorker = w
                                    },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(w.fullName, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            text = "ID: ${w.workerId} · emb=${w.embedding?.size ?: 0}d",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text("Test", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val currentWorker = selectedWorker!!
    if (report != null) {
        DiagnosticResultView(
            report = report!!,
            onRepeat = { report = null },
            onChangeWorker = {
                report = null
                selectedWorker = null
            },
            onBack = { navController.popBackStack() }
        )
        return
    }

    DebugCameraCaptureView(
        worker = currentWorker,
        isProcessing = isProcessing,
        onBack = { selectedWorker = null },
        onCapture = { bmp ->
            isProcessing = true
            scope.launch {
                val diagnostic = evaluateDiagnosticCapture(context, bmp, currentWorker)
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    report = diagnostic
                }
            }
        }
    )
}

@Composable
private fun DebugCameraCaptureView(
    worker: WorkerEntity,
    isProcessing: Boolean,
    onBack: () -> Unit,
    onCapture: (Bitmap) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_FRONT) }
    var faceStatus by remember { mutableStateOf(FaceStatus.NO_FACE) }
    val previewView = remember { PreviewView(context) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }

    val analyzer = remember(lensFacing) {
        FaceAnalyzer(
            strictMode = false,
            lensFacing = lensFacing,
            onFaceStatus = { faceStatus = it },
            onAutoCapture = { /* manual capture button drives repeated tests */ }
        )
    }

    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    LaunchedEffect(lensFacing) {
        val provider = ProcessCameraProvider.getInstance(context).get()
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(cameraExecutor, analyzer) }
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        provider.unbindAll()
        cameraRef = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        FaceOverlay(status = faceStatus, showInstructions = true)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Column {
                Text("Debug 1:N Test (Dry-Run)", color = Color(0xFFFFD43B), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("${worker.fullName} (${worker.workerId})", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (isProcessing) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color.White)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    analyzer.reset()
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                        CameraSelector.LENS_FACING_BACK
                    } else {
                        CameraSelector.LENS_FACING_FRONT
                    }
                },
                enabled = !isProcessing,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Icon(Icons.Default.FlipCameraAndroid, contentDescription = "Flip")
                Spacer(Modifier.width(6.dp))
                Text("Flip")
            }

            Button(
                onClick = {
                    val rawBmp = previewView.bitmap
                    if (rawBmp == null) {
                        Toast.makeText(context, "Camera frame not ready yet.", Toast.LENGTH_SHORT).show()
                    } else {
                        val oriented = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                            rawBmp.flipHorizontal()
                        } else {
                            rawBmp
                        }
                        onCapture(oriented)
                    }
                },
                enabled = !isProcessing,
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Capture & Verify")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticResultView(
    report: FaceMatcher.DiagnosticReport,
    onRepeat: () -> Unit,
    onChangeWorker: () -> Unit,
    onBack: () -> Unit
) {
    val decisionColor = if (report.authorized) Color(0xFF2B8A3E) else Color(0xFFC92A2A)
    val decisionBg = if (report.authorized) Color(0xFFEBFBEE) else Color(0xFFFFF5F5)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("1:N Diagnostic Result") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = decisionBg),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = if (report.authorized) "AUTHORIZED (DRY-RUN)" else "REJECTED (DRY-RUN)",
                        color = decisionColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("Reason: ${report.reason}", color = decisionColor, fontWeight = FontWeight.Medium)
                    report.rejectionMessage?.let { msg ->
                        Spacer(Modifier.height(4.dp))
                        Text(msg, color = Color(0xFF495057), fontSize = 13.sp)
                    }
                }
            }

            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricRow("Selected Worker", "${report.selectedWorkerName} (${report.selectedWorkerId})")
                    MetricRow("Face Detection", if (report.faceDetected) "Detected" else "Not detected")
                    MetricRow("Selected Similarity", formatScore(report.selectedSimilarity))
                    HorizontalDivider()
                    MetricRow(
                        "Best Match",
                        report.bestWorkerId?.let { "${report.bestWorkerName} ($it)" } ?: "N/A"
                    )
                    MetricRow("Best Score", formatScore(report.bestSimilarity))
                    MetricRow(
                        "Second-Best Match",
                        report.secondBestWorkerId?.let { "${report.secondBestWorkerName} ($it)" } ?: "N/A"
                    )
                    MetricRow("Second-Best Score", formatScore(report.secondBestSimilarity))
                    MetricRow("Similarity Margin", formatScore(report.margin))
                    MetricRow("Candidate Count", report.candidateCount.toString())
                    HorizontalDivider()
                    MetricRow("Threshold (1:N)", formatScore(FaceMatcher.DEFAULT_MATCH_THRESHOLD))
                    MetricRow("Min Margin", formatScore(FaceMatcher.DEFAULT_MIN_MARGIN))
                    MetricRow("Single-Candidate Threshold", formatScore(FaceMatcher.DEFAULT_SINGLE_CANDIDATE_THRESHOLD))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onChangeWorker,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Change Worker")
                }
                Button(
                    onClick = onRepeat,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Repeat Test")
                }
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

private fun formatScore(score: Float?): String =
    if (score == null) "N/A" else String.format(Locale.US, "%.4f", score)

private suspend fun evaluateDiagnosticCapture(
    context: android.content.Context,
    bitmap: Bitmap,
    selectedWorker: WorkerEntity
): FaceMatcher.DiagnosticReport = withContext(Dispatchers.IO) {
    val allWorkers = WorkerRepository(context).getAll()
    val namesById = allWorkers.associate { it.workerId to it.fullName }

    val faceBitmap = when (val detection = FaceDetectorHelper().detectSingleFace(bitmap)) {
        is FaceDetectionResult.SingleFace -> detection.croppedBitmap
        FaceDetectionResult.NoFace -> {
            Log.w("FACE_MATCH", "debug_test target=${selectedWorker.workerId} face_detection_failed reason=NO_FACE_DETECTED")
            return@withContext FaceMatcher.buildDiagnosticReport(
                selectedWorkerId = selectedWorker.workerId,
                selectedWorkerName = selectedWorker.fullName,
                faceDetected = false,
                evaluation = null,
                workerNamesById = namesById
            )
        }
        is FaceDetectionResult.MultipleFaces -> {
            Log.w(
                "FACE_MATCH",
                "debug_test target=${selectedWorker.workerId} face_detection_failed reason=MULTIPLE_FACES_DETECTED count=${detection.count}"
            )
            return@withContext FaceMatcher.DiagnosticReport(
                selectedWorkerId = selectedWorker.workerId,
                selectedWorkerName = selectedWorker.fullName,
                faceDetected = false,
                selectedSimilarity = null,
                bestWorkerId = null,
                bestWorkerName = null,
                bestSimilarity = null,
                secondBestWorkerId = null,
                secondBestWorkerName = null,
                secondBestSimilarity = null,
                margin = null,
                candidateCount = 0,
                authorized = false,
                reason = "MULTIPLE_FACES_DETECTED",
                rejectionMessage = "Multiple faces detected (${detection.count}). Only one person should be in frame."
            )
        }
    }

    val probeEmbedding = FaceEmbeddingManager.getEmbedding(faceBitmap)
    val candidates = FaceMatcher.activeEnrolledCandidates(allWorkers)
    val eval = FaceMatcher.evaluateTargetMatch(
        probe = probeEmbedding,
        targetId = selectedWorker.workerId,
        candidates = candidates,
        threshold = FaceMatcher.DEFAULT_MATCH_THRESHOLD,
        minMargin = FaceMatcher.DEFAULT_MIN_MARGIN,
        singleCandidateThreshold = FaceMatcher.DEFAULT_SINGLE_CANDIDATE_THRESHOLD
    )

    Log.d(
        "FACE_MATCH",
        "debug_test target=${eval.targetId} targetScore=${eval.targetScore} " +
            "bestId=${eval.bestWorkerId} bestScore=${eval.bestScore} " +
            "secondBestId=${eval.secondBestWorkerId} secondBestScore=${eval.secondBestScore} " +
            "margin=${eval.margin} candidates=${eval.candidateCount} " +
            "authorized=${eval.wouldPass} reason=${eval.reason}"
    )

    FaceMatcher.buildDiagnosticReport(
        selectedWorkerId = selectedWorker.workerId,
        selectedWorkerName = selectedWorker.fullName,
        faceDetected = true,
        evaluation = eval,
        workerNamesById = namesById
    )
}
