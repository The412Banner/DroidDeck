package com.droiddeck.launcher.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.RemoteDiscovery
import com.droiddeck.launcher.input.RemotePad
import com.droiddeck.launcher.input.RemotePairing
import kotlinx.coroutines.launch

@Composable
internal fun RemoteControllerPage(modifier: Modifier) {
    val context = LocalContext.current
    val link = RemotePad.link
    if (link != null && !link.hosting && link.connected) {
        LaunchedEffect(link) {
            if (!link.controllerOpened) {
                link.controllerOpened = true
                context.startActivity(Intent(context, RemoteControllerActivity::class.java))
            }
        }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageHeader(stringResource(R.string.remote_controller))
        if (link != null) {
            LinkGroup(context, link)
            return@Column
        }
        JoinGroup(context)
        SettingsGroup(stringResource(R.string.remote_host)) {
            ActionRow(stringResource(R.string.remote_primary), stringResource(R.string.remote_primary_hint),
                stringResource(R.string.remote_host_action), { RemotePad.start(context) }, modifier = Modifier.testTag("remote-host"))
            ActionRow(stringResource(R.string.remote_next), stringResource(R.string.remote_next_hint),
                stringResource(R.string.remote_host_action), { RemotePad.start(context, player = 1) },
                modifier = Modifier.testTag("remote-host-next"))
        }
        val prefs = remember { context.getSharedPreferences("remote-controllers", Context.MODE_PRIVATE) }
        var paired by remember { mutableStateOf(prefs.all.isNotEmpty()) }
        if (paired) SettingsGroup(stringResource(R.string.remote_paired)) {
            ActionRow(stringResource(R.string.remote_forget), stringResource(R.string.remote_forget_hint),
                stringResource(R.string.remote_forget_action), { prefs.edit().clear().apply(); paired = false },
                modifier = Modifier.testTag("remote-forget"))
        }
    }
}

@Composable
private fun JoinGroup(context: Context) {
    val discovery = remember { RemoteDiscovery(context.applicationContext) }
    DisposableEffect(discovery) {
        discovery.search()
        onDispose { discovery.close() }
    }
    SettingsGroup(stringResource(R.string.remote_join)) {
        if (discovery.hosts.isEmpty()) SettingsRow(stringResource(R.string.remote_search), stringResource(R.string.remote_search_hint)) {}
        discovery.hosts.toSortedMap().forEach { (name, address) ->
            ActionRow(name, null, stringResource(R.string.remote_connect), { RemotePad.start(context, address) },
                modifier = Modifier.testTag("remote-join"))
        }
        RemoteScanner { RemotePad.start(context, it) }
        CodeRow { RemotePad.start(context, it) }
    }
}

@Composable
private fun CodeRow(join: (java.net.InetSocketAddress) -> Unit) {
    val scope = rememberCoroutineScope()
    var digits by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(false) }
    SettingsRow(stringResource(R.string.remote_enter_code),
        stringResource(if (missing) R.string.remote_missing else R.string.remote_code_hint)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(digits, { digits = it.filter { c -> c in '0'..'9' }.take(6); missing = false },
                Modifier.width(132.dp).testTag("remote-digits"), enabled = !searching, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                placeholder = { Text("000000", color = MaterialTheme.colorScheme.onSurfaceVariant) })
            SecondaryButton(stringResource(R.string.remote_connect), enabled = digits.length == 6 && !searching,
                modifier = Modifier.testTag("remote-connect")) {
                searching = true
                scope.launch {
                    val address = try { RemotePairing.find(digits) } catch (_: java.io.IOException) { null }
                    searching = false
                    if (address == null) missing = true else join(address)
                }
            }
        }
    }
}

@Composable
private fun LinkGroup(context: Context, link: RemotePad.Link) {
    val title = if (link.hosting) stringResource(R.string.remote_listening, Build.MODEL) else stringResource(R.string.remote_join)
    SettingsGroup(title) {
        val code = link.verification
        when {
            link.failed -> SettingsRow(stringResource(R.string.remote_failed), stringResource(R.string.remote_failed_hint)) {}
            code != null -> {
                BigCode(code, stringResource(R.string.remote_verify))
                ActionRow(stringResource(R.string.remote_match), null, stringResource(R.string.remote_pair), { link.approve(true) },
                    modifier = Modifier.testTag("remote-pair"))
            }
            link.waiting -> SettingsRow(stringResource(R.string.remote_wait_peer), null) {}
            link.connected && link.hosting -> {
                val slot = link.slot
                SettingsRow(when {
                    slot == null -> stringResource(R.string.remote_connected)
                    slot < 0 -> stringResource(R.string.remote_full)
                    else -> stringResource(R.string.remote_player, slot + 1)
                }, if (slot == null) stringResource(R.string.remote_connected_hint) else null) {}
            }
            link.connected -> ActionRow(stringResource(R.string.remote_ready), stringResource(R.string.remote_controls),
                stringResource(R.string.remote_open),
                { context.startActivity(Intent(context, RemoteControllerActivity::class.java)) },
                modifier = Modifier.testTag("remote-open"))
            link.hosting && link.ready -> Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                link.qr?.let {
                    Image(remember(it) { qrBitmap(it) }, stringResource(R.string.remote_scan), Modifier.size(128.dp))
                }
                BigCode(link.code.chunked(3).joinToString(" "), stringResource(R.string.remote_invite), Modifier.testTag("remote-code"))
            }
            else -> SettingsRow(stringResource(if (link.ready) R.string.remote_retry else R.string.remote_wait), null) {}
        }
        ActionRow(stringResource(if (link.hosting) R.string.remote_host else R.string.remote_controller), null,
            stringResource(if (link.hosting) R.string.remote_stop_host else R.string.remote_stop), RemotePad::stop,
            modifier = Modifier.testTag("remote-stop"))
    }
}

@Composable
private fun BigCode(code: String, hint: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(code, fontSize = 30.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold, color = colors.onBackground, modifier = modifier)
        Text(hint, fontSize = 13.sp, color = colors.onSurfaceVariant)
    }
}
