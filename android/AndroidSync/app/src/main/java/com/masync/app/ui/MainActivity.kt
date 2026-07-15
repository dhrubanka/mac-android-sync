package com.masync.app.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.masync.app.MasyncApp
import com.masync.app.clipboard.ClipboardSync
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.files.FileTransfer
import com.masync.app.service.ConnectionService
import com.masync.app.service.DeviceRouter
import com.masync.app.service.PairingStore
import com.masync.app.service.Transfer

class MainActivity : ComponentActivity() {

    private val pendingSendUris = mutableStateListOf<Uri>()
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) FileTransfer.send(uri)
    }
    private val permsLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) requestDialerRole()
        startService(Intent(this, ConnectionService::class.java))
    }
    private val roleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        val roleManager = getSystemService(Context.ROLE_SERVICE) as RoleManager
        if (roleManager.isRoleHeld(RoleManager.ROLE_DIALER)) {
            Toast.makeText(this, "MacSync is the default dialer — calls can be controlled from Mac", Toast.LENGTH_LONG).show()
            recreate()
        } else {
            Toast.makeText(this, "Please select MacSync as the default phone app in Settings", Toast.LENGTH_LONG).show()
            openDefaultAppsSettings()
        }
    }
    private val screeningLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        val roleManager = getSystemService(Context.ROLE_SERVICE) as RoleManager
        if (roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
            Toast.makeText(this, "MacSync can now screen/decline calls", Toast.LENGTH_LONG).show()
            recreate()
        } else {
            Toast.makeText(this, "Please select MacSync as Caller ID & spam app", Toast.LENGTH_LONG).show()
            openDefaultAppsSettings()
        }
    }

    private fun openDefaultAppsSettings() {
        val intent = Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        if (intent.resolveActivity(packageManager) != null) startActivity(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PairingStore.init(this)
        ClipboardSync.start(applicationContext)
        requestPermsAndStart()
        handleIncomingShare(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    App()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShare(intent)
    }

    private fun handleIncomingShare(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { pendingSendUris.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                pendingSendUris.addAll(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList())
            }
            else -> {}
        }
    }

    private fun requestPermsAndStart() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        perms.add(Manifest.permission.READ_PHONE_STATE)
        perms.add(Manifest.permission.READ_CALL_LOG)
        perms.add(Manifest.permission.CALL_PHONE)
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.MODIFY_AUDIO_SETTINGS)
        perms.add(Manifest.permission.READ_SMS)
        perms.add(Manifest.permission.SEND_SMS)
        perms.add(Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.READ_PHONE_NUMBERS)
        val need = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) permsLauncher.launch(need.toTypedArray())
        else {
            requestDialerRole()
            startService(Intent(this, ConnectionService::class.java))
        }
    }

    private fun isDialerRoleHeld(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(Context.ROLE_SERVICE) as RoleManager
            rm.isRoleHeld(RoleManager.ROLE_DIALER)
        } else false
    }

    private fun requestDialerRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val roleManager = getSystemService(Context.ROLE_SERVICE) as RoleManager
        if (roleManager.isRoleHeld(RoleManager.ROLE_DIALER)) {
            Toast.makeText(this, "MacSync is already the default dialer", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
            roleLauncher.launch(intent)
        } catch (e: Exception) {
            android.util.Log.e("masync", "requestDialerRole failed: $e")
            openDefaultAppsSettings()
        }
    }

    private fun isScreeningRoleHeld(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(Context.ROLE_SERVICE) as RoleManager
            rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        } else false
    }

    private fun requestScreeningRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val roleManager = getSystemService(Context.ROLE_SERVICE) as RoleManager
        if (roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
            Toast.makeText(this, "MacSync already screens calls", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            screeningLauncher.launch(intent)
        } catch (e: Exception) {
            android.util.Log.e("masync", "requestScreeningRole failed: $e")
            openDefaultAppsSettings()
        }
    }

    @Composable
    private fun App() {
        val connState by ConnectionService.connectionState.collectAsState()
        val pairingState by DeviceRouter.pairingState.collectAsState()
        val transfers by DeviceRouter.transfers.collectAsState()
        val hasPendingShare = pendingSendUris.isNotEmpty()
        val isPaired = PairingStore.isPaired
        val isConnected = connState.contains("Connected")
        val isDialer by remember { mutableStateOf(isDialerRoleHeld()) }
        val isScreening by remember { mutableStateOf(isScreeningRoleHeld()) }

        Column(Modifier.fillMaxSize().padding(16.dp)) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Sync, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("MacSync", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.weight(1f))
                if (isPaired) {
                    IconButton(onClick = {
                        PairingStore.clear()
                        DeviceRouter.pairingState.value = "Idle"
                        ConnectionService.connectionState.value = "Disconnected"
                        recreate()
                    }) { Icon(Icons.Filled.Settings, contentDescription = "Reset") }
                }
            }

            if (!isDialer) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { requestDialerRole() }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Phone, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Use MacSync as default phone app")
                }
            }
            if (!isScreening) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { requestScreeningRole() }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.CallEnd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Use MacSync as caller ID & spam app")
                }
            }

            Spacer(Modifier.height(12.dp))

            // Status card
            StatusCard(connState, pairingState, isPaired, isConnected)

            Spacer(Modifier.height(12.dp))

            // Body — changes based on state
            when {
                isPaired && isConnected -> {
                    // Paired + connected — actions + activity
                    if (hasPendingShare) { PendingShareCard(); Spacer(Modifier.height(8.dp)) }
                    ActionGrid()
                    Spacer(Modifier.height(12.dp))
                    ActivityList(transfers)
                }
                pairingState.contains("PIN") || pairingState.contains("Enter") -> {
                    // Needs PIN
                    PinEntryCard()
                }
                hasPendingShare -> {
                    PendingShareCard()
                }
                else -> {
                    // Disconnected — show manual connect
                    ManualConnectCard()
                    Spacer(Modifier.height(12.dp))
                    ActivityList(transfers)
                }
            }
        }
    }

    @Composable
    private fun StatusCard(connState: String, pairingState: String, isPaired: Boolean, isConnected: Boolean) {
        val (icon, tint) = when {
            isPaired && isConnected -> Icons.Filled.CheckCircle to MaterialTheme.colorScheme.primary
            isConnected -> Icons.Filled.CloudSync to MaterialTheme.colorScheme.tertiary
            connState.contains("Searching") -> Icons.Filled.WifiFind to MaterialTheme.colorScheme.tertiary
            else -> Icons.Filled.CloudOff to MaterialTheme.colorScheme.outline
        }
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(connState, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    if (pairingState.isNotBlank() && pairingState != "Idle") {
                        Text(pairingState, style = MaterialTheme.typography.labelSmall,
                             color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }

    @Composable
    private fun ActionGrid() {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ActionTile("Sync\nClipboard", Icons.Filled.ContentPasteGo) { ClipboardSync.broadcastNow() }
            ActionTile("Send\nFile", Icons.Filled.AttachFile) { pickFile.launch(arrayOf("*/*")) }
            ActionTile("Send\nURL", Icons.Filled.Link) {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val text = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: return@ActionTile
                if (text.startsWith("http")) {
                    DeviceRouter.send(Envelope.make(Envelope.URL_OPEN, MasyncApp.identity.deviceId,
                        payload = Payload(url = text)))
                }
            }
        }
    }

    @Composable
    private fun ActionTile(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
        OutlinedButton(onClick = onClick, modifier = Modifier.size(width = 110.dp, height = 72.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(2.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 2)
            }
        }
    }

    @Composable
    private fun PinEntryCard() {
        var pin by remember { mutableStateOf("") }
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text("Enter PIN", style = MaterialTheme.typography.titleMedium)
                Text("Enter the 6-digit PIN shown on your Mac", style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 6 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text("6-digit PIN") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { DeviceRouter.submitPin(pin) },
                       enabled = pin.length == 6, modifier = Modifier.fillMaxWidth()) {
                    Text("Pair", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    @Composable
    private fun ManualConnectCard() {
        var host by remember { mutableStateOf("") }
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text("Manual Connect", style = MaterialTheme.typography.titleMedium)
                Text("If discovery fails, enter your Mac's IP", style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Mac IP (e.g. 192.168.1.6)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    val h = host.trim()
                    if (h.isNotEmpty()) {
                        startService(Intent(this@MainActivity, ConnectionService::class.java)
                            .setAction(ConnectionService.ACTION_CONNECT)
                            .putExtra(ConnectionService.EXTRA_HOST, h)
                            .putExtra(ConnectionService.EXTRA_PORT, 47191))
                    }
                }, enabled = host.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("Connect")
                }
            }
        }
    }

    @Composable
    private fun PendingShareCard() {
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text("Pending Share", style = MaterialTheme.typography.titleSmall)
                pendingSendUris.forEach { uri ->
                    Text(uri.lastPathSegment ?: uri.toString(), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    pendingSendUris.forEach { FileTransfer.send(it) }
                    pendingSendUris.clear()
                }) { Text("Send to Mac") }
            }
        }
    }

    @Composable
    private fun ActivityList(transfers: List<Transfer>) {
        if (transfers.isEmpty()) return
        Column {
            Text("Activity", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(transfers) { t ->
                    TransferCard(t)
                }
            }
        }
    }

    @Composable
    private fun TransferCard(t: Transfer) {
        val canOpen = t.state == "done" && t.localPath != null
        val containerColor = when (t.state) {
            "failed" -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
            "done" -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = containerColor),
            onClick = { if (canOpen) openTransfer(t) }
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // File type icon badge
                FileTypeBadge(t)
                Spacer(Modifier.width(12.dp))
                // Info column
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                    Spacer(Modifier.height(2.dp))
                    Text(transferMeta(t), style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.outline, maxLines = 1)
                    if (t.state == "accepting" || t.state == "pending" || t.state == "inProgress") {
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { if (t.total > 0) (t.done.toFloat() / t.total.toFloat()).coerceIn(0f, 1f) else 0f },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                            trackColor = MaterialTheme.colorScheme.surface,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                // Status chip
                StatusChip(t)
                if (canOpen) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Filled.OpenInNew, contentDescription = "Open", modifier = Modifier.size(16.dp),
                         tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    @Composable
    private fun FileTypeBadge(t: Transfer) {
        val isImage = isImageFile(t.name)
        val thumb = rememberThumbnail(t.localPath, t.name)

        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center
        ) {
            if (thumb != null && isImage) {
                androidx.compose.foundation.Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            } else {
                val (icon, bgColor) = fileTypeInfo(t)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = bgColor.copy(alpha = 0.15f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = bgColor)
                    }
                }
            }
        }
    }

    @Composable
    private fun rememberThumbnail(localPath: String?, name: String): android.graphics.Bitmap? {
        if (localPath == null || !isImageFile(name)) return null
        var bitmap by remember(localPath) { mutableStateOf<android.graphics.Bitmap?>(null) }
        LaunchedEffect(localPath) {
            bitmap = loadThumbnail(localPath)
        }
        return bitmap
    }

    private fun isImageFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return listOf("jpg","jpeg","png","gif","webp","bmp","heic","raw").contains(ext)
    }

    private fun loadThumbnail(path: String): android.graphics.Bitmap? {
        return try {
            if (path.startsWith("content://")) {
                val uri = android.net.Uri.parse(path)
                android.media.ThumbnailUtils.extractThumbnail(
                    android.provider.MediaStore.Images.Media.getBitmap(
                        MasyncApp.instance.contentResolver, uri
                    ),
                    200, 200
                )
            } else {
                android.media.ThumbnailUtils.extractThumbnail(
                    android.graphics.BitmapFactory.decodeFile(path), 200, 200
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    @Composable
    private fun StatusChip(t: Transfer) {
        val (label, color) = when (t.state) {
            "done" -> "Sent" to MaterialTheme.colorScheme.primary
            "failed" -> "Failed" to MaterialTheme.colorScheme.error
            "accepting" -> "Receiving…" to MaterialTheme.colorScheme.tertiary
            "pending" -> "Pending" to MaterialTheme.colorScheme.outline
            "inProgress" -> "In progress" to MaterialTheme.colorScheme.tertiary
            else -> t.state.replaceFirstChar { it.uppercase() } to MaterialTheme.colorScheme.outline
        }
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = color.copy(alpha = 0.12f),
            modifier = Modifier.heightIn(min = 24.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall,
                 color = color, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }

    private fun transferMeta(t: Transfer): String {
        val parts = mutableListOf<String>()
        // Direction
        parts.add(when (t.kind) {
            "fileIn" -> "Received"
            "fileOut" -> "Sent"
            "clipboard" -> "Clipboard"
            else -> t.kind.replaceFirstChar { it.uppercase() }
        })
        // Size
        if (t.total > 0) {
            parts.add(android.text.format.Formatter.formatShortFileSize(this, t.total))
        }
        // Time
        val elapsed = System.currentTimeMillis() - t.timestamp
        val timeStr = when {
            elapsed < 60_000 -> "Just now"
            elapsed < 3_600_000 -> "${elapsed / 60_000}m ago"
            elapsed < 86_400_000 -> "${elapsed / 3_600_000}h ago"
            else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(t.timestamp))
        }
        parts.add(timeStr)
        return parts.joinToString(" · ")
    }

    private fun fileTypeInfo(t: Transfer): Pair<androidx.compose.ui.graphics.vector.ImageVector, androidx.compose.ui.graphics.Color> {
        val ext = t.name.substringAfterLast('.', "").lowercase()
        return when {
            t.kind == "clipboard" -> Icons.Filled.ContentPaste to androidx.compose.ui.graphics.Color(0xFF6366F1)
            listOf("jpg","jpeg","png","gif","webp","bmp","heic","raw").contains(ext) ->
                Icons.Filled.Image to androidx.compose.ui.graphics.Color(0xFF8B5CF6)
            listOf("mp4","mov","avi","mkv","webm").contains(ext) ->
                Icons.Filled.VideoFile to androidx.compose.ui.graphics.Color(0xFFEF4444)
            listOf("mp3","aac","wav","flac","m4a","ogg").contains(ext) ->
                Icons.Filled.AudioFile to androidx.compose.ui.graphics.Color(0xFFF59E0B)
            listOf("pdf").contains(ext) ->
                Icons.Filled.PictureAsPdf to androidx.compose.ui.graphics.Color(0xFFEF4444)
            listOf("doc","docx","txt","rtf","md").contains(ext) ->
                Icons.Filled.Description to androidx.compose.ui.graphics.Color(0xFF3B82F6)
            listOf("xls","xlsx","csv").contains(ext) ->
                Icons.Filled.TableChart to androidx.compose.ui.graphics.Color(0xFF10B981)
            listOf("zip","rar","7z","tar","gz").contains(ext) ->
                Icons.Filled.FolderZip to androidx.compose.ui.graphics.Color(0xFFF59E0B)
            else -> Icons.Filled.InsertDriveFile to androidx.compose.ui.graphics.Color(0xFF9CA3AF)
        }
    }

    private fun openTransfer(t: Transfer) {
        val path = t.localPath ?: return
        try {
            val uri = if (path.startsWith("content://")) {
                android.net.Uri.parse(path)
            } else {
                androidx.core.content.FileProvider.getUriForFile(
                    this, "com.masync.app.fileprovider", java.io.File(path))
            }
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri, getMimeFromName(t.name))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.e("masync", "Failed to open file", e)
        }
    }

    private fun getMimeFromName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
}