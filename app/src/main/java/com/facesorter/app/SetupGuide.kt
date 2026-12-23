package com.facesorter.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val guide = listOf(
    "Start here: sort your photos" to listOf(
        "Open Scan (or Sort my photos on Home) and let it finish. You can use other apps meanwhile.",
        "Open People. Tap a person to see their photos, and give them a name.",
        "Find me: take a selfie to jump to your own photos."),
    "Make a group and invite" to listOf(
        "Open Groups, tap New group, write a group name and your name.",
        "Keep approval on if you want to check each new member.",
        "Open the group, tap Add, then Choose photos or videos, or Add a whole album.",
        "Open Invite in the group and show the QR code, or send the link. Anyone with it can ask to join, so send it only to your people."),
    "Join a group" to listOf(
        "Open Groups, tap Join with invite.",
        "Tap Scan QR code, or paste the invite link.",
        "Write your name and tap Join group. Take a selfie if the app asks.",
        "If approval is on, wait until the admin taps Approve. Then tap Check again."),
    "Share and save group photos" to listOf(
        "Open a photo to Share or Save it, or press and hold to select many.",
        "Save all to phone is in the group's menu (three dots).",
        "Groups work over the internet: same Wi-Fi, another Wi-Fi or mobile data."),
    "Use one group on phone and laptop" to listOf(
        "In the group, open the menu (three dots) and tap Use on another phone or laptop.",
        "On the laptop: Face Orbit, Groups, paste the admin link, Add group.",
        "A group made on the laptop: scan its QR here to join it.",
        "Never give the admin link to anyone else. It controls the group."),
    "Bring phone photos to the laptop" to listOf(
        "Connect the phone with a USB cable and unlock it.",
        "On the phone's USB notification choose File transfer. USB debugging is not needed.",
        "On the laptop: Face Orbit, Phone, choose the time period, Copy photos.",
        "Then tap Sort these photos."),
    "Year rewind" to listOf(
        "Open Best, then Year rewind poster.",
        "Choose Everyone or one person, and the year.",
        "Auto pick takes one photo for each month. Change or Remove any month.",
        "Select, share or save: pick any number of photos to share or save.",
        "Make a poster or a video from the chosen photos."),
    "More" to listOf(
        "Find text: search screenshots and papers by the words in them.",
        "Drive link: paste a public Google Drive folder link to get only your photos.",
        "Settings, Look and bottom bar: theme, colour, size and tabs."),
)

@Composable
fun SetupGuide(onClose: () -> Unit) {
    var open by remember { mutableIntStateOf(0) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 72.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Spacer(Modifier.width(6.dp))
                    Text("Setup guide", style = MaterialTheme.typography.headlineSmall)
                }
                guide.forEachIndexed { i, (title, steps) ->
                    Card(Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            if (open == i) steps.forEachIndexed { n, step -> Text("${n + 1}.  $step", style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
        }
    }
}
