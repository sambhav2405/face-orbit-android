package com.facesorter.app

import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.filled.PlayArrow
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.facesorter.core.GroupApi
import com.facesorter.core.GroupCrypto
import com.facesorter.core.GroupError
import com.facesorter.core.RemotePhoto
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
private fun bitmapOf(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

private fun writeShareImage(ctx: Context, id: String, bytes: ByteArray): Uri {
    val dir = File(ctx.cacheDir, "group_share").apply { mkdirs() }
    val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    val f = File(dir, "$safeId.jpg")
    f.writeBytes(bytes)
    return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
}

private fun shareGroupUris(ctx: Context, uris: List<Uri>, whatsapp: Boolean) {
    if (uris.isEmpty()) return
    val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "image/*"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (whatsapp) {
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try { ctx.startActivity(Intent(i).setPackage(pkg)); return } catch (_: android.content.ActivityNotFoundException) { }
        }
        toast(ctx, "WhatsApp not found \u2013 choose another app")
    }
    ctx.startActivity(Intent.createChooser(i, "Share photos"))
}

/** Runs a server call off the main thread and shows what went wrong. */
private fun CoroutineScope.server(ctx: Context, onBusy: (Boolean) -> Unit = {}, work: () -> Unit, after: () -> Unit = {}) = launch {
    onBusy(true)
    try {
        withContext(Dispatchers.IO) { work() }
        after()
    } catch (e: GroupError) {
        toast(ctx, e.message ?: "Server error")
    } catch (e: Exception) {
        toast(ctx, "Could not reach the server. Check the internet, or try mobile data instead of Wi-Fi.")
    } finally {
        onBusy(false)
    }
}

// ------------------------------------------------------------------------------------------------ list, create, join
@Composable
fun GroupsTab(invite: String?, onInviteUsed: () -> Unit, onOpen: (Membership) -> Unit) {
    val ctx = LocalContext.current
    var list by remember { mutableStateOf(Memberships.load(ctx)) }
    var create by rememberSaveable { mutableStateOf(false) }
    var join by rememberSaveable { mutableStateOf(false) }
    var joinText by rememberSaveable { mutableStateOf("") }
    var scan by remember { mutableStateOf(false) }
    if (scan) QrScan { text -> scan = false; if (text != null) { joinText = text; join = true } }
    LaunchedEffect(invite) { if (invite != null) { joinText = invite; join = true; onInviteUsed() } }

    if (GROUP_SERVER.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Group sharing is not switched on yet", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("The server for it has not been connected in this version.")
        }
        return
    }

    var user by remember { mutableStateOf(Account.load(ctx)?.user) }
    var account by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Share event photos privately", style = MaterialTheme.typography.titleMedium)
                    Text(user?.let { "Logged in as $it" } ?: "Log in to create a group", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(onClick = { account = true }, shape = CircleShape, color = Color.Transparent) {
                    if (user != null) Initial(user!!) else Box(Modifier.size(46.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                        contentAlignment = Alignment.Center) { Icon(Icons.Default.Person, "Log in") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                Button(modifier = Modifier.weight(1f).height(52.dp), onClick = { if (user == null) account = true else create = true }) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("New group")
                }
                FilledTonalButton(modifier = Modifier.weight(1f).height(52.dp), onClick = { joinText = ""; join = true }) { Text("Join with invite") }
            }
        }
        item {
            OutlinedButton(modifier = Modifier.fillMaxWidth().height(52.dp), onClick = { scan = true }) { Text("Scan QR code to join") }
        }
        if (list.isEmpty()) item {
            Panel("How it works") {
                Step(1, "Make a group", "For a wedding, trip or function. Log in once to create it.")
                Step(2, "Send the invite", "Friends join by link or QR and take a short selfie.")
                Step(3, "Everyone gets their photos", "Each person sees the photos they are in, even when your phone is off.")
            }
        } else item { Text("Your groups", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(list, key = { it.groupId }) { g ->
            Surface(onClick = { onOpen(g) }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Initial(g.name)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(if (g.admin) "Admin" else "Member", style = MaterialTheme.typography.bodySmall,
                            color = if (g.admin) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Row(Modifier.padding(top = 10.dp, start = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Photos are encrypted on your phone before upload; the key travels only inside the invite. " +
                    "Face numbers are scrambled with the same key before they reach the server.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (account) AccountDialog(user, onClose = { account = false }) { account = false; user = Account.load(ctx)?.user; list = Memberships.load(ctx) }
    if (create) CreateDialog(onClose = { create = false }) { m -> create = false; list = Memberships.load(ctx); onOpen(m) }
    if (join) JoinDialog(joinText, onClose = { join = false }) { m -> join = false; list = Memberships.load(ctx); onOpen(m) }
}

/** A round badge with the first letter of a name. */
@Composable
private fun Initial(name: String) {
    Box(Modifier.size(46.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun Toggle(text: String, value: Boolean, note: String = "", onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(value, null)
    }
}

/** A titled block that keeps related things together. */
@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title.isNotEmpty()) Text(title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
private fun Step(number: Int, title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(30.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A whole screen for a form: title with a close button on top, the main button always in reach below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullPage(title: String, onClose: () -> Unit, busy: Boolean, bottom: (@Composable () -> Unit)? = null,
                     content: @Composable ColumnScope.() -> Unit) {
    val gap = phoneBarHeight()
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            Modifier.fillMaxSize().imePadding(),
            topBar = {
                Column {
                    TopAppBar(title = { Text(title) },
                        navigationIcon = { IconButton(enabled = !busy, onClick = onClose) { Icon(Icons.Default.Close, "Close") } })
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            bottomBar = { Box(Modifier.padding(bottom = gap)) { if (bottom != null) Box(Modifier.padding(16.dp)) { bottom() } } },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
        }
    }
}

@Composable
private fun Agree(value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onChange)
        Text("I agree: I will share only photos I am allowed to share, nothing illegal or hurtful, and I accept that face " +
            "numbers are used to find people in photos. (Under 18: a parent agrees.)", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CreateDialog(onClose: () -> Unit, onDone: (Membership) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("groups", Context.MODE_PRIVATE) }
    var name by rememberSaveable { mutableStateOf("") }
    var me by rememberSaveable { mutableStateOf(prefs.getString("me", "") ?: "") }
    var shareAll by rememberSaveable { mutableStateOf(false) }
    var approval by rememberSaveable { mutableStateOf(true) }
    var uploadByAll by rememberSaveable { mutableStateOf(false) }
    var download by rememberSaveable { mutableStateOf(true) }
    var days by rememberSaveable { mutableIntStateOf(30) }
    var agree by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    FullPage("New group", onClose, busy, bottom = {
        Button(enabled = !busy && agree && name.isNotBlank() && me.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                var made: Membership? = null
                scope.server(ctx, { busy = it }, {
                    val key = GroupCrypto.newKey()
                    val r = GroupApi(GROUP_SERVER).create(JSONObject().put("name", name.trim()).put("adminName", me.trim())
                        .put("shareAll", shareAll).put("approval", approval)
                        .put("uploadByAll", uploadByAll).put("allowDownload", download).put("days", days),
                        Account.load(ctx) ?: throw GroupError(401, "Sign in first"))
                    made = Membership(r.getString("groupId"), name.trim(), r.getString("memberId"), r.getString("token"), key, true)
                    Memberships.add(ctx, made!!)
                    prefs.edit().putString("me", me.trim()).apply()
                }) { onDone(made!!) }
        }) { Text("Create group") }
    }) {
        Panel("Details") {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Group name") }, singleLine = true)
            OutlinedTextField(me, { me = it }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true)
        }
        Panel("Privacy") {
            Toggle("Everyone sees all photos", shareAll, "Off: each person sees only photos they are in") { shareAll = it }
            Toggle("I approve each new member", approval) { approval = it }
            if (!approval) Text("Without approval, anyone who has the invite gets in at once.", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            Toggle("Members may add photos", uploadByAll) { uploadByAll = it }
            Toggle("Members may save photos", download) { download = it }
        }
        Panel("Delete automatically after") {
            Segmented(listOf(7 to "7 days", 30 to "30 days", 90 to "90 days"), days, { days = it })
            Text("The group and its photos are removed from the server then.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Agree(agree) { agree = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountDialog(user: String?, onClose: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var signUp by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    fun submit() {
        error = when {
            !Regex("[A-Za-z0-9_.]{4,24}").matches(name.trim()) -> "User name: 4 to 24 letters or numbers, no spaces."
            password.length < 8 -> "Password needs at least 8 characters."
            signUp && password != again -> "The two passwords are not the same."
            else -> ""
        }
        if (error.isNotEmpty()) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { if (signUp) Account.signUp(ctx, name, password) else Account.logIn(ctx, name, password) }
                toast(ctx, if (signUp) "Account created" else "Logged in")
                onDone()
            } catch (e: GroupError) { error = e.message ?: "Server error" }
            catch (e: Exception) { error = "No connection. Check the internet." }
            busy = false
        }
    }

    val gap = phoneBarHeight()
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(bottom = gap).imePadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TextButton(enabled = !busy, onClick = onClose) { Text("Close") }
                if (user == null) {
                    Text(if (signUp) "Create your account" else "Welcome back", style = MaterialTheme.typography.headlineMedium)
                    Text("An account lets you create groups, get them back on a new phone, and upload to them from your laptop. " +
                        "You do not need one to join a group or to sort photos.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!signUp, { signUp = false; error = "" }, { Text("Log in") })
                        FilterChip(signUp, { signUp = true; error = "" }, { Text("Create account") })
                    }
                    val look = if (show) VisualTransformation.None else PasswordVisualTransformation()
                    val keys = KeyboardOptions(keyboardType = KeyboardType.Password)
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("User name") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
                        visualTransformation = look, keyboardOptions = keys,
                        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } })
                    if (signUp) {
                        OutlinedTextField(again, { again = it }, Modifier.fillMaxWidth(), label = { Text("Password again") }, singleLine = true,
                            visualTransformation = look, keyboardOptions = keys)
                        Text("No email or phone number is asked, so a forgotten password cannot be reset. Write it down.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    Button(enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = { submit() }) {
                        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        else Text(if (signUp) "Create account" else "Log in")
                    }
                } else {
                    Text(user, style = MaterialTheme.typography.headlineMedium)
                    Text("You are logged in. Your group list is saved, locked with your password.\n\n" +
                        "On the laptop app press Cloud groups and log in with the same name and password.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { Account.signOut(ctx); onDone() }) { Text("Log out") }
                    Text("Logging out removes the group list from this phone. Log in again to get it back.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("Delete account", color = MaterialTheme.colorScheme.error) }
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete your account?") },
        text = { Text("Your account and every group you created are deleted for everyone. This cannot be undone.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                scope.server(ctx, { busy = it }, { GroupApi(GROUP_SERVER).deleteAccount(Account.load(ctx)!!); Account.signOut(ctx) }) { onDone() }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
private fun JoinDialog(initial: String, onClose: () -> Unit, onDone: (Membership) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("groups", Context.MODE_PRIVATE) }
    var invite by rememberSaveable { mutableStateOf(initial) }
    var me by rememberSaveable { mutableStateOf(prefs.getString("me", "") ?: "") }
    var agree by rememberSaveable { mutableStateOf(false) }
    var selfie by remember { mutableStateOf<Selfie?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }
    if (camera) LiveSelfie { s, why -> camera = false; if (s != null) selfie = s; note = why }
    val parsed = GroupCrypto.parseInvite(invite)
    var scan by remember { mutableStateOf(false) }
    if (scan) QrScan { text -> scan = false; if (text != null) invite = text }
    FullPage("Join a group", onClose, busy, bottom = {
        Button(enabled = !busy && agree && parsed != null && me.isNotBlank() && selfie != null, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                var made: Membership? = null
                scope.server(ctx, { busy = it }, {
                    val (code, key) = parsed!!
                    val s = selfie!!
                    val r = GroupApi(GROUP_SERVER).join(code, me.trim(), GroupCrypto.seal(key, s.packed(), "selfie"), key, s.faces)
                    made = Membership(r.getString("groupId"), r.getString("name"), r.getString("memberId"), r.getString("token"), key, false)
                    Memberships.add(ctx, made!!)
                    prefs.edit().putString("me", me.trim()).apply()
                }) { onDone(made!!) }
        }) { Text("Join group") }
    }) {
        Panel("1. Invite") {
            FilledTonalButton(onClick = { scan = true }, modifier = Modifier.fillMaxWidth()) { Text("Scan QR code") }
            OutlinedTextField(invite, { invite = it }, Modifier.fillMaxWidth(), label = { Text("Paste the invite link") }, maxLines = 3)
            if (invite.isNotBlank() && parsed == null) Text("This does not look like an invite.", color = MaterialTheme.colorScheme.error)
            OutlinedTextField(me, { me = it }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true)
        }
        Panel("2. Your selfie") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val taken = selfie
                if (taken != null) Image(taken.preview.asImageBitmap(), null, Modifier.size(72.dp).clip(CircleShape))
                else Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                    contentAlignment = Alignment.Center) { Icon(Icons.Default.Face, null, Modifier.size(34.dp)) }
                FilledTonalButton(onClick = { camera = true }) { Text(if (selfie == null) "Take live selfie" else "Take again") }
            }
            if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Text("A short live check (blink, turn your head). The admin sees the pictures to check it is you.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Agree(agree) { agree = it }
    }
}

// ------------------------------------------------------------------------------------------------ one group
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun GroupScreen(group: Membership, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ui by ScanState.ui.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var photos by remember { mutableStateOf<List<RemotePhoto>>(emptyList()) }
    var next by remember { mutableStateOf<String?>(null) }
    var onlyMine by rememberSaveable { mutableStateOf(!group.admin) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<RemotePhoto?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var invite by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var albums by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var menu by remember { mutableStateOf(false) }
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else onBack() }

    val g = info?.optJSONObject("group")
    val me = info?.optJSONObject("me")
    val isActive = me?.optString("status") == "active"
    val canSave = group.admin || g?.optBoolean("allowDownload") == true

    // no screenshots when the admin has switched saving off
    DisposableEffect(canSave, info != null) {
        val window = (ctx as? Activity)?.window
        if (info != null && !canSave) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    LaunchedEffect(reload, onlyMine, ui.running) {
        if (ui.running) return@LaunchedEffect
        busy = true; problem = ""
        try {
            withContext(Dispatchers.IO) {
                val api = group.api()
                val i = api.info()
                info = i
                if (i.getJSONObject("me").getString("status") == "active") {
                    val first = api.photos(group.key, onlyMine, null)       // show what is known at once
                    photos = first.photos; next = first.next
                    if (i.getJSONObject("me").optBoolean("hasFace")) {
                        api.findMe()                                         // then look for new ones
                        val page = api.photos(group.key, onlyMine, null)
                        photos = page.photos; next = page.next
                        info = api.info()
                    }
                }
            }
        } catch (e: GroupError) {
            problem = e.message ?: "Server error"
            if (e.status == 401 || e.status == 410) Memberships.remove(ctx, group.groupId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = "No connection to the server. Check the internet."
        }
        busy = false
    }

    fun work(mode: String, uris: List<Uri> = emptyList(), keys: List<String> = emptyList()) {
        ScanState.pickedUris = uris
        ScanState.pickedKeys = keys
        ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java)
            .putExtra("mode", mode).putExtra("group", group.groupId).putExtra("onlyMine", onlyMine))
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) work("gupload", it) }
    val askAlbums = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scope.launch { albums = withContext(Dispatchers.IO) { Gallery.albums(ctx) } }
    }
    var myCamera by remember { mutableStateOf(false) }
    if (myCamera) LiveSelfie { s, why ->
        myCamera = false
        if (s != null) scope.server(ctx, { busy = it }, { group.api().setMyFace(group.key, s.faces) }) { reload++ }
        else if (why.isNotEmpty()) toast(ctx, why)
    }

    val shareable = remember(photos) { photos.filter { it.video == 0 } }
    LaunchedEffect(photos, canSave) { selected = if (canSave) selected.intersect(shareable.map { it.id }.toSet()) else emptySet() }
    fun shareSelected(whatsapp: Boolean) {
        val ids = shareable.filter { it.id in selected }.map { it.id }.take(30)
        if (ids.isEmpty()) return
        var uris: List<Uri> = emptyList()
        scope.server(ctx, { busy = it }, {
            val api = group.api()
            uris = ids.map { id -> writeShareImage(ctx, id, api.photo(group.key, id)) }
        }) {
            selected = emptySet()
            shareGroupUris(ctx, uris, whatsapp)
        }
    }
    fun saveSelected() {
        val ids = shareable.filter { it.id in selected }.map { it.id }
        if (ids.isEmpty()) return
        scope.server(ctx, { busy = it }, {
            val api = group.api()
            ids.forEach { id -> saveToGallery(ctx, group, id, api.photo(group.key, id)) }
        }) {
            selected = emptySet()
            toast(ctx, "Saved ${ids.size} photos in Pictures/FaceOrbit")
        }
    }

    val waiting = info?.optJSONArray("members")?.let { a -> (0 until a.length()).count { a.getJSONObject(it).getString("status") == "pending" } } ?: 0
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (selected.isNotEmpty()) Text("${selected.size} selected")
                    else Column {
                        Text(g?.optString("name") ?: group.name, maxLines = 1)
                        Text((if (group.admin) "Admin" else "Member") + (g?.takeIf { it.has("photos") }?.let { " · ${it.optInt("photos")} " + if (it.optInt("photos") == 1) "photo" else "photos" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = { if (selected.isNotEmpty()) selected = emptySet() else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (selected.isNotEmpty() && canSave) {
                        IconButton(enabled = !busy, onClick = { shareSelected(whatsapp = false) }) { Icon(Icons.Default.Share, "Share selected photos") }
                        IconButton(onClick = { selected = if (selected.size == shareable.size) emptySet() else shareable.map { it.id }.toSet() }) {
                            Icon(Icons.Default.SelectAll, "Select all")
                        }
                    } else {
                        if (isActive && canSave && shareable.isNotEmpty()) IconButton(onClick = { selected = shareable.map { it.id }.toSet() }) {
                            Icon(Icons.Default.SelectAll, "Select photos")
                        }
                        if (isActive) IconButton(onClick = { invite = true }) { Icon(Icons.Default.Share, "Invite") }
                        if (group.admin && info != null) IconButton(onClick = { manage = true }) {
                            BadgedBox(badge = { if (waiting > 0) Badge { Text("$waiting") } }) { Icon(Icons.Default.Settings, "Manage") }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }) {
                                if (isActive) DropdownMenuItem({ Text("Refresh") }, { menu = false; reload++ })
                                if (canSave && photos.isNotEmpty()) DropdownMenuItem({ Text("Save all to phone") }, { menu = false; work("gsave") }, enabled = !ui.running)
                                DropdownMenuItem({ Text(if (group.admin) "Delete group" else "Leave group", color = MaterialTheme.colorScheme.error) },
                                    { menu = false; leave = true })
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (selected.isNotEmpty() && canSave) Surface(tonalElevation = 6.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1FA855), contentColor = Color.White),
                        onClick = { shareSelected(whatsapp = true) }) { Text("WhatsApp") }
                    OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { shareSelected(whatsapp = false) }) { Text("Share") }
                    FilledTonalButton(enabled = !busy, onClick = { saveSelected() }) { Text("Save") }
                }
            }
        },
        floatingActionButton = {
            if (selected.isEmpty() && isActive && me?.optBoolean("canUpload") == true && !ui.running) {
                var add by remember { mutableStateOf(false) }
                Box {
                    ExtendedFloatingActionButton(onClick = { add = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add") })
                    DropdownMenu(add, { add = false }) {
                        DropdownMenuItem({ Text("Choose photos or videos") }, {
                            add = false; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        })
                        DropdownMenuItem({ Text("Add a whole album") }, {
                            add = false
                            if (hasMedia(ctx)) scope.launch { albums = withContext(Dispatchers.IO) { Gallery.albums(ctx) } }
                            else askAlbums.launch(mediaPermission())
                        })
                    }
                }
            }
        },
    ) { pad ->
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (busy && info == null) Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.onBackground)
                        Text("Opening group\u2026", style = MaterialTheme.typography.titleSmall)
                    }
                    else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (problem.isNotEmpty()) Panel("") {
                        Text(problem, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { reload++ }) { Text("Try again") }
                    }
                    if (ui.running) ProgressCard(ui.phase, ui.done, ui.total, { ScanState.cancel = true })
                    else if (ui.message.isNotEmpty()) Text(ui.message, style = MaterialTheme.typography.bodySmall)
                    if (info != null && !isActive) {
                        EmptyState(Icons.Default.Lock, "Waiting for approval", "The admin has to let you in. Check again after a while.")
                        FilledTonalButton(onClick = { reload++ }, modifier = Modifier.fillMaxWidth()) { Text("Check again") }
                    }
                    if (waiting > 0) Panel("") {
                        Text(if (waiting == 1) "1 person is waiting to join" else "$waiting people are waiting to join", style = MaterialTheme.typography.titleSmall)
                        Button(onClick = { manage = true }) { Text("Review") }
                    }
                    if (isActive && me?.optBoolean("hasFace") == false) Panel("") {
                        Text("Find your photos", style = MaterialTheme.typography.titleSmall)
                        Text("Take a selfie so the group can pick out the photos you are in.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { myCamera = true }) { Text("Add my selfie") }
                    }
                    if (isActive) {
                        Segmented(listOf(true to "My photos", false to if (group.admin || g?.optBoolean("shareAll") == true) "All photos" else "Mine + added"),
                            onlyMine, { onlyMine = it })
                        if (photos.isEmpty() && !busy) EmptyState(Icons.Default.Face, "No photos here yet",
                            if (onlyMine) "Photos you appear in will show here." else "Add photos to start sharing.")
                    }
                    // if the group could not be loaded, leaving must still be possible
                    if (info == null && !busy) TextButton(onClick = { leave = true }) { Text(if (group.admin) "Delete group" else "Leave group") }
                }
            }
            itemsIndexed(photos, key = { _, p -> p.id }) { i, p ->
                val bmp = remember(p.id) { bitmapOf(p.thumb)?.asImageBitmap() }
                val on = p.id in selected
                Box(
                    Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant)
                        .combinedClickable(
                            onClick = {
                                if (selected.isNotEmpty() && canSave && p.video == 0) selected = if (on) selected - p.id else selected + p.id
                                else open = p
                            },
                            onLongClick = { if (canSave && p.video == 0) selected = if (on) selected - p.id else selected + p.id },
                        ),
                ) {
                    if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (p.video > 0) Icon(Icons.Default.PlayArrow, "Video", Modifier.align(Alignment.Center).size(40.dp)
                        .background(Color(0x99000000), CircleShape).padding(6.dp), tint = Color.White)
                    if (on) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp)) }
                    }
                }
                if (i == photos.lastIndex && next != null) LaunchedEffect(next) {
                    val cursor = next ?: return@LaunchedEffect
                    try {
                        val page = withContext(Dispatchers.IO) { group.api().photos(group.key, onlyMine, cursor) }
                        photos = photos + page.photos.filter { n -> photos.none { it.id == n.id } }; next = page.next
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { }
                }
            }
        }
    }

    open?.let { p ->
        if (p.video > 0) VideoDialog(group, p, canSave, onClose = { open = null }, onDeleted = { photos = photos.filter { it.id != p.id }; open = null })
        else PhotoDialog(group, p, canSave, onClose = { open = null }, onDeleted = { photos = photos.filter { it.id != p.id }; open = null })
    }
    if (invite) InviteDialog(GroupCrypto.invite(g?.optString("code") ?: "", group.key), g?.optString("name") ?: group.name) { invite = false }
    if (manage) info?.let { ManageDialog(group, it, onChanged = { reload++ }, onClose = { manage = false }) }

    albums?.let { list ->
        AlertDialog(
            onDismissRequest = { albums = null },
            title = { Text("Add a whole album") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(list) { (name, n) ->
                        Text("$name ($n)", Modifier.fillMaxWidth().clickable {
                            albums = null
                            scope.launch {
                                val images = withContext(Dispatchers.IO) { Gallery.images(ctx, name) }
                                work("gupload", images.map { it.uri }, images.map { it.key })
                            }
                        }.padding(vertical = 12.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { albums = null }) { Text("Cancel") } },
        )
    }

    if (leave) AlertDialog(
        onDismissRequest = { leave = false },
        title = { Text(if (group.admin) "Delete this group?" else "Leave this group?") },
        text = {
            Text(if (group.admin) "All its photos and face data are deleted from the server for everyone. This cannot be undone. Photos on phones are not touched."
            else "Your face data and the photos you added are deleted from the server. Photos on your phone are not touched.")
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                scope.server(ctx, { busy = it }, {
                    try {
                        if (group.admin) group.api().deleteGroup() else group.api().removeMember(group.memberId, true)
                    } catch (e: GroupError) {
                        if (e.status != 401 && e.status != 410) throw e          // already gone: just forget it here
                    }
                    Memberships.remove(ctx, group.groupId)
                }) { leave = false; onBack() }
            }) { Text(if (group.admin) "Delete" else "Leave") }
        },
        dismissButton = { TextButton(onClick = { leave = false }) { Text("Cancel") } },
    )
}

@Composable
private fun PhotoDialog(group: Membership, photo: RemotePhoto, canSave: Boolean, onClose: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bytes by remember(photo.id) { mutableStateOf<ByteArray?>(null) }
    var failed by remember(photo.id) { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    LaunchedEffect(photo.id) {
        try { bytes = withContext(Dispatchers.IO) { group.api().photo(group.key, photo.id) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val gap = phoneBarHeight()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).padding(bottom = gap).padding(8.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val full = remember(bytes) { bytes?.let { bitmapOf(it)?.asImageBitmap() } }
                if (full != null) Image(full, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else if (failed) Text("Could not load this photo. Try again in a minute.", color = Color.White)
                else CircularProgressIndicator()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = onClose) { Text("Close") }
                if (canSave) TextButton(enabled = bytes != null, onClick = {
                    val uri = writeShareImage(ctx, photo.id, bytes!!)
                    shareGroupUris(ctx, listOf(uri), whatsapp = false)
                }) { Text("Share") }
                if (canSave) TextButton(enabled = bytes != null, onClick = {
                    scope.server(ctx, work = { saveToGallery(ctx, group, photo.id, bytes!!) }) { toast(ctx, "Saved in Pictures/FaceOrbit") }
                }) { Text("Save") }
                if (canSave) TextButton(enabled = bytes != null, onClick = {
                    var saved: Uri? = null
                    scope.server(ctx, work = { saved = saveToGallery(ctx, group, photo.id, bytes!!) }) { openInGallery(ctx, saved!!) }
                }) { Text("Gallery") }
                if (group.admin || photo.own) TextButton(onClick = { confirm = "delete" }) { Text("Delete") }
                if (!photo.own) TextButton(onClick = { confirm = "report" }) { Text("Report") }
            }
        }
    }
    if (confirm.isNotEmpty()) AlertDialog(
        onDismissRequest = { confirm = "" },
        title = { Text(if (confirm == "delete") "Delete from the group?" else "Report this photo?") },
        text = { Text(if (confirm == "delete") "It is removed for everyone. Copies already saved on phones stay." else "The admin is told and can delete it.") },
        confirmButton = {
            TextButton(onClick = {
                val what = confirm
                confirm = ""
                scope.server(ctx, work = {
                    if (what == "delete") group.api().deletePhoto(photo.id) else group.api().report(photo.id, "Please remove this photo")
                }) { if (what == "delete") onDeleted() else toast(ctx, "The admin has been told") }
            }) { Text("Yes") }
        },
        dismissButton = { TextButton(onClick = { confirm = "" }) { Text("No") } },
    )
}

@Composable
private fun VideoDialog(group: Membership, video: RemotePhoto, canSave: Boolean, onClose: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember(video.id) { mutableStateOf<java.io.File?>(null) }
    var got by remember(video.id) { mutableIntStateOf(0) }
    var failed by remember(video.id) { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    val temp = remember(video.id) { java.io.File(ctx.cacheDir, "watch_${video.id}.mp4") }
    LaunchedEffect(video.id) {
        try {
            withContext(Dispatchers.IO) { temp.outputStream().use { out -> fetchVideo(group, video.id, video.video, out) { got = it } } }
            file = temp
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    DisposableEffect(video.id) { onDispose { temp.delete() } }
    val gap = phoneBarHeight()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).padding(bottom = gap).padding(8.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val ready = file
                if (ready != null) androidx.compose.ui.viewinterop.AndroidView({ c ->
                    android.widget.VideoView(c).apply {
                        setVideoPath(ready.path)
                        setMediaController(android.widget.MediaController(c).also { it.setAnchorView(this) })
                        setOnPreparedListener { start() }
                    }
                })
                else if (failed) Text("Could not load this video. Try again in a minute.", color = Color.White)
                else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Loading ${100 * got / maxOf(1, video.video)}%", color = Color.White)
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = onClose) { Text("Close") }
                if (canSave) TextButton(enabled = file != null, onClick = {
                    val from = file ?: return@TextButton
                    scope.server(ctx, work = { saveVideoToGallery(ctx, group, video.id) { out -> from.inputStream().use { it.copyTo(out) } } }) {
                        toast(ctx, "Saved in Movies/FaceOrbit")
                    }
                }) { Text("Save") }
                if (group.admin || video.own) TextButton(onClick = { confirm = "delete" }) { Text("Delete") }
                if (!video.own) TextButton(onClick = { confirm = "report" }) { Text("Report") }
            }
        }
    }
    if (confirm.isNotEmpty()) AlertDialog(
        onDismissRequest = { confirm = "" },
        title = { Text(if (confirm == "delete") "Delete from the group?" else "Report this video?") },
        text = { Text(if (confirm == "delete") "It is removed for everyone. Copies already saved on phones stay." else "The admin is told and can delete it.") },
        confirmButton = {
            TextButton(onClick = {
                val what = confirm
                confirm = ""
                scope.server(ctx, work = {
                    if (what == "delete") group.api().deletePhoto(video.id) else group.api().report(video.id, "Please remove this video")
                }) { if (what == "delete") onDeleted() else toast(ctx, "The admin has been told") }
            }) { Text("Yes") }
        },
        dismissButton = { TextButton(onClick = { confirm = "" }) { Text("No") } },
    )
}

private fun qr(text: String): Bitmap {
    val size = 600
    val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val px = IntArray(size * size) { if (bits.get(it % size, it / size)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
private fun InviteDialog(invite: String, groupName: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val link = GROUP_SERVER.trimEnd('/') + "/j#" + invite
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Invite") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(groupName, style = MaterialTheme.typography.titleMedium)
                Image(remember(link) { qr(link).asImageBitmap() }, "QR code", Modifier.size(220.dp).clip(MaterialTheme.shapes.medium))
                Text("Send it only to people you want in this group: the invite also unlocks the photos.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("invite", link))
                }) { Text("Copy invite") }
            }
        },
        confirmButton = {
            Button(onClick = {
                val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "Join \"$groupName\" on Face Orbit to get your photos:\n$link")
                ctx.startActivity(Intent.createChooser(i, "Send invite"))
            }) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun ManageDialog(group: Membership, info: JSONObject, onChanged: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val g = info.getJSONObject("group")
    var busy by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<JSONObject?>(null) }
    val members = info.optJSONArray("members")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
    fun run(work: () -> Unit) = scope.server(ctx, { busy = it }, work) { onChanged() }
    fun setting(key: String, value: Boolean) = run { group.api().change(JSONObject().put(key, value)) }

    val others = members.filter { it.getString("role") != "admin" }
    FullPage("Manage group", onClose, false) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("${g.optInt("photos")} ${if (g.optInt("photos") == 1) "photo" else "photos"} · ${g.optLong("bytes") / 1_000_000} MB used", color = MaterialTheme.colorScheme.onSurfaceVariant)
        val (pending, joined) = others.partition { it.getString("status") == "pending" }
        if (pending.isNotEmpty()) Panel("Waiting to join (${pending.size})") {
            for (m in pending) {
                val id = m.getString("id")
                val crops = remember(id) {
                    try { unpackSelfie(GroupCrypto.open(group.key, Base64.decode(m.optString("selfie"), Base64.DEFAULT), "selfie")) }
                    catch (_: Exception) { emptyList<ByteArray>() }
                }
                Text(m.getString("name"), style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    crops.forEach { c -> bitmapOf(c)?.let { Image(it.asImageBitmap(), null, Modifier.size(64.dp).clip(CircleShape)) } }
                }
                Text("Is this really them?", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && crops.isNotEmpty(), onClick = {
                        run {
                            val faces = facesFromCrops(ctx, crops) ?: throw GroupError(400, "This selfie is not usable. Reject and ask them to join again.")
                            group.api().approve(id, group.key, faces)
                        }
                    }) { Text("Approve") }
                    OutlinedButton(enabled = !busy, onClick = { run { group.api().removeMember(id, false) } }) { Text("Reject") }
                }
            }
        }
        info.optJSONArray("reports")?.takeIf { it.length() > 0 }?.let { r ->
            Panel("Reported photos (${r.length()})") {
                for (i in 0 until minOf(r.length(), 10)) {
                    val id = r.getJSONObject(i).getString("photoId")
                    TextButton(enabled = !busy, onClick = { run { group.api().deletePhoto(id) } }) {
                        Text("Delete reported photo ${i + 1}", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Panel("Members (${joined.size})") {
            if (joined.isEmpty()) Text("Nobody has joined yet. Share the invite.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (m in joined) {
                val id = m.getString("id")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Initial(m.getString("name"))
                    Spacer(Modifier.width(12.dp))
                    Text(m.getString("name"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    IconButton(enabled = !busy, onClick = { remove = m }) { Icon(Icons.Default.Delete, "Remove from group") }
                }
                Toggle("May add photos", m.optBoolean("canUpload")) { yes -> run { group.api().allowUpload(id, yes) } }
                HorizontalDivider()
            }
        }
        Panel("Settings") {
            Toggle("Everyone sees all photos", g.optBoolean("shareAll")) { setting("shareAll", it) }
            Toggle("I approve each new member", g.optBoolean("approval")) { setting("approval", it) }
            Toggle("Members may add photos", g.optBoolean("uploadByAll")) { setting("uploadByAll", it) }
            Toggle("Members may save photos", g.optBoolean("allowDownload")) { setting("allowDownload", it) }
            Toggle("Stop new people joining", g.optBoolean("closed")) { setting("closed", it) }
            OutlinedButton(enabled = !busy, onClick = { run { group.api().change(JSONObject().put("newCode", true)) } }) {
                Text("New code (old invites stop)")
            }
        }
    }
    remove?.let { m ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Remove ${m.getString("name")}?") },
            text = { Text("They lose access at once. Photos they already saved stay on their phone.") },
            confirmButton = { TextButton(onClick = { val id = m.getString("id"); remove = null; run { group.api().removeMember(id, false) } }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } },
        )
    }
}
