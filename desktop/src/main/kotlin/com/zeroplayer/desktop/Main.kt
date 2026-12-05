package com.zeroplayer.desktop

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.zeroplayer.tidalsync.MatchStatus
import java.awt.Desktop
import java.net.URI

private val Gold = Color(0xFFD4AF37)
private val ZeroColors: ColorScheme =
    darkColorScheme(
        primary = Gold,
        onPrimary = Color.Black,
        background = Color.Black,
        onBackground = Color(0xFFF3E6B8),
        surface = Color(0xFF111111),
        onSurface = Color(0xFFF3E6B8),
        surfaceVariant = Color(0xFF1B1710),
        onSurfaceVariant = Color(0xFFCDBE8A),
        outline = Color(0xFF6B5A22),
    )

fun main() =
    application {
        Window(onCloseRequest = ::exitApplication, title = "Zero Player") {
            MaterialTheme(colorScheme = ZeroColors) {
                val store = remember { DesktopStore() }
                val library = remember { LibraryPlayer(store) }
                val convert = remember { ConvertController(store, library::localFiles, { library.folder }) }
                var tab by remember { mutableIntStateOf(0) }
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Biblioteca") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Spotify → TIDAL") })
                    }
                    if (tab == 0) LibraryScreen(library) else ConvertScreen(convert, library)
                }
            }
        }
    }

private fun openLink(url: String) {
    runCatching { if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url)) }
}

@Composable
private fun ConvertScreen(c: ConvertController, library: LibraryPlayer) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Zero Player — Spotify → TIDAL", style = MaterialTheme.typography.headlineSmall, color = Gold)
        Text(
            "Encontra no TIDAL as músicas de uma playlist, álbum ou faixa do Spotify (por ISRC) e cria a playlist na sua conta. " +
                "Para ouvir offline em FLAC, use o app oficial do TIDAL.",
            style = MaterialTheme.typography.bodySmall,
        )

        // Conexão com o TIDAL
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (c.connected) "TIDAL: conectado" else "TIDAL: desconectado", color = Gold)
                OutlinedTextField(
                    value = c.clientId,
                    onValueChange = c::saveClientId,
                    label = { Text("Client ID (developer.tidal.com)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "No seu app do TIDAL, cadastre o redirect ${LoopbackLogin.REDIRECT_URI} e os escopos user.read, playlists.read e playlists.write.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (c.connected) {
                        OutlinedButton(onClick = c::disconnect) { Text("Desconectar") }
                    } else {
                        Button(onClick = c::connect) { Text("Conectar ao TIDAL") }
                    }
                    OutlinedButton(onClick = { openLink("https://developer.tidal.com/dashboard") }) { Text("Como obter") }
                }
            }
        }

        // Origem
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = c.link,
                onValueChange = { c.link = it },
                label = { Text("Link do Spotify (playlist, álbum ou música)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = c::loadSource, enabled = c.phase != Phase.LOADING) { Text("Carregar") }
        }

        c.errorMessage?.let { Text(it, color = Color(0xFFFF8A80)) }

        when (c.phase) {
            Phase.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            Phase.IDLE -> Unit
            else -> {
                Text("${c.sourceName}: ${c.sourceTracks.size} faixas, ${c.isrcCount} com ISRC", color = Gold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = c::checkLocal) { Text("Conferir na minha biblioteca") }
                    if (c.localMatches.isNotEmpty()) {
                        val found = c.localMatches.count { it.file != null }
                        Text("$found de ${c.localMatches.size} já estão no computador", color = Gold)
                        OutlinedButton(onClick = { library.playQueue(c.localMatches.mapNotNull { it.file }) }, enabled = found > 0) { Text("Tocar as que tenho") }
                        OutlinedButton(onClick = { c.exportM3u8() }, enabled = found > 0) { Text("Salvar .m3u8") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = c::findOnTidal, enabled = c.connected && c.phase != Phase.MATCHING && c.phase != Phase.CREATING) {
                        Text("Procurar no TIDAL")
                    }
                    if (c.phase == Phase.MATCHING || c.phase == Phase.CREATING) {
                        OutlinedButton(onClick = c::cancel) { Text("Cancelar") }
                    }
                }
            }
        }

        if (c.phase == Phase.MATCHING) {
            c.progress?.let {
                LinearProgressIndicator(progress = { it.fraction }, modifier = Modifier.fillMaxWidth())
                Text("${it.processed}/${it.total} · certas ${it.matched} · revisar ${it.review} · não achadas ${it.notFound}")
            }
        }

        if (c.matches.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = c::selectAll) { Text("Marcar todas") }
                OutlinedButton(onClick = c::selectNone) { Text("Desmarcar") }
                Text("${c.selected.size} selecionadas")
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(c.matches, key = { it.source.position }) { m ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = m.source.position in c.selected,
                            onCheckedChange = { c.toggle(m.source.position) },
                            enabled = m.tidal != null,
                        )
                        Column(Modifier.weight(1f)) {
                            Text("${m.source.title} — ${m.source.artists.joinToString(", ")}")
                            val status =
                                when (m.status) {
                                    MatchStatus.MATCHED -> "Encontrada"
                                    MatchStatus.REVIEW -> "Revisar"
                                    MatchStatus.NOT_FOUND -> "Não encontrada"
                                }
                            val detail = m.tidal?.let { " · TIDAL: ${it.fullTitle} (${it.bestQuality})" }.orEmpty()
                            Text(
                                "$status (${(m.confidence * 100).toInt()}%)$detail ${m.notes.joinToString("; ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = c.playlistName,
                    onValueChange = { c.playlistName = it },
                    label = { Text("Nome da playlist no TIDAL") },
                    singleLine = true,
                    modifier = Modifier.width(360.dp),
                )
                Button(onClick = c::createPlaylist, enabled = c.selected.isNotEmpty() && c.phase != Phase.CREATING) {
                    Text("Criar playlist no TIDAL")
                }
                c.createdUrl?.let { url -> OutlinedButton(onClick = { openLink(url) }) { Text("Abrir no TIDAL") } }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        Column(Modifier.fillMaxWidth().height(90.dp)) {
            c.log.takeLast(5).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LibraryScreen(p: LibraryPlayer) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Biblioteca local", style = MaterialTheme.typography.headlineSmall, color = Gold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = {
                val dialog = javax.swing.JFileChooser(p.folder.ifBlank { null })
                dialog.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
                if (dialog.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) p.scan(dialog.selectedFile.absolutePath)
            }) { Text("Escolher pasta") }
            OutlinedButton(onClick = p::findDuplicates, enabled = p.tracks.isNotEmpty()) { Text("Procurar duplicatas") }
            Text(p.folder.ifBlank { "Nenhuma pasta escolhida" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (p.duplicates.isNotEmpty()) {
            val saved = p.duplicates.sumOf { it.savedBytes } / 1_048_576
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${p.duplicates.size} músicas repetidas, ${p.duplicates.sumOf { it.remove.size }} cópias menores (~$saved MB). A melhor qualidade é mantida.", color = Gold)
                Button(onClick = p::moveDuplicates) { Text("Mover cópias para _duplicatas") }
            }
        }
        OutlinedTextField(
            value = p.filter,
            onValueChange = { p.filter = it },
            label = { Text("Buscar na biblioteca") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        p.message?.let { Text(it, color = Color(0xFFFF8A80)) }
        if (p.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        val list = p.visible()
        Text(
            "${list.size} faixas" + if (p.queue.isNotEmpty()) " · fila com ${p.queue.size}" else "",
            style = MaterialTheme.typography.bodySmall,
        )
        if (p.queue.isNotEmpty()) OutlinedButton(onClick = p::clearQueue) { Text("Limpar fila") }
        if (p.history.isNotEmpty() && p.filter.isBlank()) {
            Text(
                "Recentes: " + p.history.take(3).joinToString(" · ") { java.io.File(it).nameWithoutExtension },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(list, key = { it.file.absolutePath }) { t ->
                val active = t == p.current
                Row(
                    Modifier.fillMaxWidth().clickable { p.play(t) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = if (active) Gold else MaterialTheme.colorScheme.onBackground)
                        Text(t.folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(t.format, style = MaterialTheme.typography.bodySmall, color = Gold)
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.current?.title ?: "Nada tocando", color = Gold)
                    if (p.info.isNotBlank()) Text(p.info, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = p::previous) { Text("⏮") }
                Button(onClick = p::togglePause) { Text(if (p.playing) "⏸" else "▶") }
                OutlinedButton(onClick = p::next) { Text("⏭") }
                OutlinedButton(onClick = p::stop) { Text("⏹") }
            }
        }
    }
}
