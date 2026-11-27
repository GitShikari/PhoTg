package app.photg.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import java.io.File

@Composable
fun AppRoot(vm: AppViewModel) {
    val auth by vm.authState.collectAsState()
    val chatId by vm.chatId.collectAsState()
    val err by vm.error.collectAsState()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            auth == "authorizationStateWaitTdlibParameters" || auth == "authorizationStateLoggingOut" ||
                auth == "authorizationStateClosing" || auth == "authorizationStateClosed" -> Centered { CircularProgressIndicator() }
            auth != "authorizationStateReady" -> LoginScreen(vm, auth)
            chatId == 0L -> GroupSetupScreen(vm)
            else -> GalleryNav(vm)
        }
    }
    if (err != null) AlertDialog(
        onDismissRequest = { vm.error.value = null },
        confirmButton = { TextButton({ vm.error.value = null }) { Text("OK") } },
        title = { Text("Something went wrong") },
        text = { Text(err ?: "") },
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }

// ---------------- Login ----------------

@Composable
fun LoginScreen(vm: AppViewModel, auth: String) {
    val busy by vm.busy.collectAsState()
    var value by rememberSaveable(auth) { mutableStateOf("") }
    val (title, hint, submit) = when (auth) {
        "authorizationStateWaitPhoneNumber" -> Triple("Log in to Telegram", "Phone number with country code (+92…)", vm::submitPhone)
        "authorizationStateWaitCode" -> Triple("Enter the code", "Code sent to your Telegram app", vm::submitCode)
        "authorizationStateWaitPassword" -> Triple("Two-step verification", "Your Telegram cloud password", vm::submitPassword)
        else -> Triple("Unsupported login step", auth, { _: String -> })
    }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("PhoTg", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = value, onValueChange = { value = it },
            label = { Text(hint) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                keyboardType = when (auth) {
                    "authorizationStateWaitPhoneNumber" -> KeyboardType.Phone
                    "authorizationStateWaitCode" -> KeyboardType.Number
                    else -> KeyboardType.Password
                }
            ),
            visualTransformation = if (auth == "authorizationStateWaitPassword") PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = { submit(value) }, enabled = !busy && value.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Continue")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "PhoTg logs in as your own Telegram account so it can create a private group and upload originals up to 2 GB.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// ---------------- Group setup ----------------

@Composable
fun GroupSetupScreen(vm: AppViewModel) {
    val groups by vm.groups.collectAsState()
    val busy by vm.busy.collectAsState()
    var name by rememberSaveable { mutableStateOf("${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}") }
    LaunchedEffect(Unit) { if (vm.groups.value == null) vm.loadGroups() }

    LazyColumn(Modifier.fillMaxSize().padding(20.dp)) {
        item {
            Spacer(Modifier.height(32.dp))
            Text("Choose a backup group", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text("Create a new group for this device, or reconnect to one you used before (e.g. after reinstalling).",
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(name, { name = it }, label = { Text("New group name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button({ vm.createGroup(name) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Create new group") }
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Existing PhoTg groups", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else TextButton({ vm.loadGroups() }) { Text("Refresh") }
            }
        }
        val list = groups.orEmpty()
        if (groups != null && list.isEmpty()) item { Text("None found.", style = MaterialTheme.typography.bodyMedium) }
        items(list) { g ->
            val mine = g.deviceId == vm.prefs.deviceId
            ListItem(
                headlineContent = { Text(g.title) },
                supportingContent = { Text(if (mine) "This install" else "Another device / earlier install") },
                leadingContent = { Icon(Icons.Default.Folder, null) },
                modifier = Modifier.clickable(enabled = !busy) { vm.selectGroup(g.chatId) },
            )
            HorizontalDivider()
        }
    }
}

// ---------------- Gallery ----------------

private sealed interface Route {
    data object Home : Route
    data class Folder(val name: String) : Route
    data object Settings : Route
}

@Composable
fun GalleryNav(vm: AppViewModel) {
    var route by remember { mutableStateOf<Route>(Route.Home) }
    LaunchedEffect(Unit) { vm.refreshLocal() }
    BackHandler(enabled = route != Route.Home) { route = Route.Home }
    when (val r = route) {
        Route.Home -> HomeScreen(vm, onFolder = { route = Route.Folder(it) }, onSettings = { route = Route.Settings })
        is Route.Folder -> FolderScreen(vm, r.name) { route = Route.Home }
        Route.Settings -> SettingsScreen(vm) { route = Route.Home }
    }
}

@Composable
private fun SyncBar(vm: AppViewModel) {
    val s by vm.syncStatus.collectAsState()
    if (s.message.isEmpty()) return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(s.message, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (s.running) {
            Spacer(Modifier.height(4.dp))
            if (s.total > 0) LinearProgressIndicator(progress = { s.done.toFloat() / s.total }, Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, onFolder: (String) -> Unit, onSettings: () -> Unit) {
    val folders by vm.folders.collectAsState()
    Scaffold(topBar = {
        TopAppBar(title = { Text("PhoTg") }, actions = {
            IconButton({ vm.syncNow() }) { Icon(Icons.Default.Sync, "Sync now") }
            IconButton(onSettings) { Icon(Icons.Default.Settings, "Settings") }
        })
    }) { pad ->
        Column(Modifier.padding(pad)) {
            SyncBar(vm)
            if (folders.isEmpty()) Centered { Text("No photos yet") }
            LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize().padding(8.dp)) {
                items(folders, key = { it.name }) { f ->
                    Card(Modifier.padding(6.dp).clickable { onFolder(f.name) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                            f.items.firstOrNull()?.let { Thumb(vm, it, Modifier.fillMaxSize()) }
                        }
                        Column(Modifier.padding(8.dp)) {
                            Text(f.name.substringAfterLast('/'), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                buildString {
                                    append("${f.items.size} items")
                                    if (f.pending > 0) append(" · ${f.pending} to upload")
                                    if (f.cloudOnly > 0) append(" · ${f.cloudOnly} in cloud")
                                },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderScreen(vm: AppViewModel, name: String, onBack: () -> Unit) {
    val folders by vm.folders.collectAsState()
    val busy by vm.busy.collectAsState()
    val folder = folders.firstOrNull { it.name == name }
    val ctx = LocalContext.current
    val open = { uri: Uri, video: Boolean ->
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (video) "video/*" else "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (folder != null && folder.cloudOnly > 0) TextButton({ vm.restoreFolder(folder) }, enabled = !busy) {
                    Text("Download ${folder.cloudOnly}")
                }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad)) {
            SyncBar(vm)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize()) {
                items(folder?.items.orEmpty(), key = { it.key }) { item ->
                    Box(Modifier.aspectRatio(1f).padding(1.dp).clickable(enabled = !busy) {
                        val l = item.local
                        if (l != null) open(l.uri, l.isVideo)
                        else item.remote?.let { r -> vm.restore(r) { open(it, item.isVideo) } }
                    }) {
                        Thumb(vm, item, Modifier.fillMaxSize())
                        if (item.isVideo) Icon(Icons.Default.PlayCircle, null, tint = Color.White,
                            modifier = Modifier.align(Alignment.Center).size(32.dp))
                        StateBadge(item.state, Modifier.align(Alignment.BottomEnd).padding(4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StateBadge(s: SyncState, modifier: Modifier) {
    val (icon, tint) = when (s) {
        SyncState.Synced -> Icons.Default.CloudDone to Color(0xFF4CAF50)
        SyncState.Pending -> Icons.Default.CloudUpload to Color(0xFFFFB300)
        SyncState.CloudOnly -> Icons.Default.CloudDownload to Color(0xFF29B6F6)
    }
    Box(modifier.size(22.dp).background(Color(0x99000000), CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, s.name, tint = tint, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun Thumb(vm: AppViewModel, item: GalleryItem, modifier: Modifier) {
    val ctx = LocalContext.current
    val l = item.local
    if (l != null) {
        AsyncImage(
            model = ImageRequest.Builder(ctx).data(l.uri).size(400).crossfade(true)
                .apply { if (l.isVideo) decoderFactory(VideoFrameDecoder.Factory()) }.build(),
            contentDescription = l.name, contentScale = ContentScale.Crop,
            modifier = modifier.background(Color.DarkGray),
        )
    } else {
        val r = item.remote!!
        val path by produceState<String?>(r.thumbPath?.takeIf { File(it).exists() }, r.messageId) {
            if (value == null) value = vm.thumbFor(r)
        }
        AsyncImage(
            model = path?.let { File(it) }, contentDescription = r.name, contentScale = ContentScale.Crop,
            modifier = modifier.background(Color.DarkGray),
        )
    }
}

// ---------------- Settings ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var charging by remember { mutableStateOf(vm.prefs.requireCharging) }
    var auto by remember { mutableStateOf(vm.prefs.autoSync) }
    var confirmFree by remember { mutableStateOf<List<Uri>?>(null) }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        vm.refreshLocal()
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad)) {
            item {
                ListItem(
                    headlineContent = { Text("Only sync while charging") },
                    supportingContent = { Text("Applies to automatic syncs. \"Sync now\" always runs.") },
                    trailingContent = { Switch(charging, { charging = it; vm.setRequireCharging(it) }) },
                )
                ListItem(
                    headlineContent = { Text("Auto-sync new photos & videos") },
                    supportingContent = { Text("Uploads new media shortly after it appears. A full check also runs every 6 hours.") },
                    trailingContent = { Switch(auto, { auto = it; vm.setAutoSync(it) }) },
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Sync now") },
                    modifier = Modifier.clickable { vm.syncNow(); onBack() },
                )
                ListItem(
                    headlineContent = { Text("Re-read library from Telegram") },
                    supportingContent = { Text("Rebuilds the index from the group's topics.") },
                    modifier = Modifier.clickable { vm.reindex(); onBack() },
                )
                ListItem(
                    headlineContent = { Text("Free up space") },
                    supportingContent = { Text("Delete local copies that are already backed up on Telegram.") },
                    modifier = Modifier.clickable { confirmFree = vm.freeableUris() },
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Switch backup group") },
                    modifier = Modifier.clickable { vm.switchGroup() },
                )
                ListItem(
                    headlineContent = { Text("Log out of Telegram", color = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable { vm.logOut() },
                )
                Spacer(Modifier.height(16.dp))
                Text("Nothing is ever deleted from Telegram by PhoTg.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp))
            }
        }
    }
    confirmFree?.let { uris ->
        AlertDialog(
            onDismissRequest = { confirmFree = null },
            title = { Text("Free up space") },
            text = { Text(if (uris.isEmpty()) "Nothing to free yet." else "Delete ${uris.size} files from this phone? They stay in your Telegram group.") },
            confirmButton = {
                TextButton({
                    confirmFree = null
                    if (uris.isNotEmpty()) {
                        val pi = MediaStore.createDeleteRequest(ctx.contentResolver, uris)
                        deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    }
                }) { Text(if (uris.isEmpty()) "OK" else "Delete") }
            },
            dismissButton = { if (uris.isNotEmpty()) OutlinedButton({ confirmFree = null }) { Text("Cancel") } },
        )
    }
}
