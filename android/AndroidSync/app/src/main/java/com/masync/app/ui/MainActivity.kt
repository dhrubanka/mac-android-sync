package com.masync.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
        startService(Intent(this, ConnectionService::class.java))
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) perms.add(Manifest.permission.READ_PHONE_STATE)
        perms.add(Manifest.permission.READ_SMS)
        perms.add(Manifest.permission.SEND_SMS)
        val need = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) permsLauncher.launch(need.toTypedArray())
        else startService(Intent(this, ConnectionService::class.java))
    }

    @Composable
    private fun App() {
        val connState by ConnectionService.connectionState.collectAsState()
        val pairingState by DeviceRouter.pairingState.collectAsState()
        val transfers by DeviceRouter.transfers.collectAsState()
        val hasPendingShare = pendingSendUris.isNotEmpty()
        val isPaired = PairingStore.isPaired
        val isConnected = connState.contains("Connected")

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
        Text("Activity", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(4.dp))
        LazyColumn {
            items(transfers) { t ->
                TransferRow(t)
            }
        }
    }

    @Composable
    private fun TransferRow(t: Transfer) {
        val canOpen = t.state == "done" && t.localPath != null
        val icon = transferIcon(t)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp),
                 tint = when(t.state) { "done" -> MaterialTheme.colorScheme.primary; "failed" -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.outline })
            Spacer(Modifier.width(8.dp))
            Text(t.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(t.state, style = MaterialTheme.typography.labelSmall,
                 color = when(t.state) { "done" -> MaterialTheme.colorScheme.primary; "failed" -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.outline })
            if (canOpen) {
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = { openTransfer(t) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Filled.OpenInNew, contentDescription = "Open file", modifier = Modifier.size(16.dp))
                }
            }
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

    private fun transferIcon(t: Transfer): androidx.compose.ui.graphics.vector.ImageVector {
        val ext = t.name.substringAfterLast('.', "").lowercase()
        return when {
            t.kind == "clipboard" -> Icons.Filled.ContentPaste
            listOf("jpg","jpeg","png","gif","webp","bmp").contains(ext) -> Icons.Filled.Image
            listOf("mp4","mov","avi","mkv").contains(ext) -> Icons.Filled.VideoFile
            listOf("mp3","aac","wav","flac").contains(ext) -> Icons.Filled.AudioFile
            listOf("pdf").contains(ext) -> Icons.Filled.PictureAsPdf
            else -> Icons.Filled.InsertDriveFile
        }
    }
}