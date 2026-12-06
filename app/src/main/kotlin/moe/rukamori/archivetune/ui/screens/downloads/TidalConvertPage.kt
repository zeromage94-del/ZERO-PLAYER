/*
 * Zero Player (2026) | Spotify -> TIDAL conversion via the official TIDAL API
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.ui.screens.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroplayer.tidalsync.LoginHelp
import com.zeroplayer.tidalsync.MatchMethod
import com.zeroplayer.tidalsync.MatchStatus
import com.zeroplayer.tidalsync.TrackMatch
import moe.rukamori.archivetune.spotify.SpotifyTracksQueue
import moe.rukamori.archivetune.tidal.TidalAuthCoordinator
import moe.rukamori.archivetune.tidal.TidalSyncPhase
import moe.rukamori.archivetune.tidal.TidalSyncUiState
import moe.rukamori.archivetune.tidal.TidalSyncViewModel
import moe.rukamori.archivetune.ui.main.LocalPlayerConnection

/**
 * Aba "TIDAL" da tela de downloads: converte playlist/álbum/música do Spotify para o TIDAL
 * por ISRC e cria a playlist na conta do usuário pela API oficial. O download offline em
 * FLAC acontece no app oficial do TIDAL.
 */
@Composable
internal fun TidalConvertPage(
    contentPadding: PaddingValues,
    viewModel: TidalSyncViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val playerConnection = LocalPlayerConnection.current
    val listState = rememberLazyListState()
    val busy =
        state.phase == TidalSyncPhase.LOADING_SOURCE ||
            state.phase == TidalSyncPhase.MATCHING ||
            state.phase == TidalSyncPhase.CREATING

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "account") {
            AccountCard(
                state = state,
                onClientIdChange = viewModel::onClientIdChange,
                onConnect = { viewModel.startLogin()?.let { url -> runCatching { uriHandler.openUri(url) } } },
                onDisconnect = viewModel::disconnect,
                onOpenDeveloperSite = { runCatching { uriHandler.openUri("https://developer.tidal.com/dashboard") } },
            )
        }

        item(key = "source") {
            SectionCard(title = "Link do Spotify") {
                OutlinedTextField(
                    value = state.link,
                    onValueChange = viewModel::onLinkChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !busy,
                    label = { Text("Playlist, álbum ou música") },
                    placeholder = { Text("https://open.spotify.com/playlist/...") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::loadSource, enabled = !busy && state.link.isNotBlank()) {
                        Text("Carregar")
                    }
                    if (busy) {
                        OutlinedButton(onClick = viewModel::cancel) { Text("Cancelar") }
                    }
                }
                if (state.sourceTracks.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "\"${state.sourceName}\": ${state.sourceTracks.size} faixas, ${state.isrcCount} com ISRC",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        if (state.phase == TidalSyncPhase.LOADING_SOURCE) {
            item(key = "loading") { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
        }

        if (state.sourceTracks.isNotEmpty()) {
            item(key = "match") {
                SectionCard(title = "Correspondência no TIDAL") {
                    Text(
                        "Procura cada faixa pelo ISRC; sem ISRC, por título, artista e duração. " +
                            "Versões ao vivo, remixes e durações diferentes ficam para você revisar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::findOnTidal, enabled = !busy && state.connected) {
                            Text("Encontrar no TIDAL")
                        }
                        OutlinedButton(
                            onClick = {
                                val tracks = viewModel.selectedSpotifyTracks()
                                if (tracks.isNotEmpty()) {
                                    playerConnection?.playQueue(
                                        SpotifyTracksQueue(title = state.sourceName, initialTracks = tracks, totalCount = tracks.size),
                                    )
                                }
                            },
                            enabled = !busy && playerConnection != null,
                        ) { Text("Tocar no Zero Player") }
                    }
                    state.progress?.let { p ->
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${p.processed}/${p.total} • ${p.matched} encontradas • ${p.review} revisar • ${p.notFound} não encontradas",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        if (state.matches.isNotEmpty()) {
            item(key = "create") {
                SectionCard(title = "Criar playlist no TIDAL") {
                    OutlinedTextField(
                        value = state.playlistName,
                        onValueChange = viewModel::onPlaylistNameChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !busy,
                        label = { Text("Nome da playlist") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::createPlaylist, enabled = !busy && state.selectedCount > 0 && state.connected) {
                            Text("Criar com ${state.selectedCount} faixas")
                        }
                        TextButton(onClick = viewModel::selectAll, enabled = !busy) { Text("Todas") }
                        TextButton(onClick = viewModel::selectNone, enabled = !busy) { Text("Nenhuma") }
                    }
                    if (state.phase == TidalSyncPhase.CREATING) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { if (state.selectedCount == 0) 0f else state.addedCount.toFloat() / state.selectedCount },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    state.createdPlaylistUrl?.let { url ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Playlist criada. Abra no app do TIDAL e toque em Download para ouvir offline em FLAC.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) { Text("Abrir no TIDAL") }
                    }
                }
            }

            itemsIndexed(state.matches, key = { index, _ -> "m$index" }) { index, match ->
                MatchRow(
                    match = match,
                    checked = index in state.selected,
                    enabled = !busy && match.tidal != null,
                    onToggle = { viewModel.toggle(index) },
                )
            }
        }

        state.error?.let { error ->
            item(key = "error") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.onErrorContainer)
                        TextButton(onClick = viewModel::dismissError) { Text("OK") }
                    }
                }
            }
        }

        if (state.log.isNotEmpty()) {
            item(key = "log") {
                SectionCard(title = "Registro") {
                    state.log.takeLast(12).forEach { line ->
                        Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountCard(
    state: TidalSyncUiState,
    onClientIdChange: (String) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenDeveloperSite: () -> Unit,
) {
    var showHelp by remember { mutableStateOf(!state.connected) }
    val clipboard = LocalClipboardManager.current
    SectionCard(title = if (state.connected) "TIDAL conectado" else "Conectar TIDAL") {
        if (!state.connected) {
            OutlinedTextField(
                value = state.clientId,
                onValueChange = onClientIdChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Client ID do seu app TIDAL") },
                trailingIcon = {
                    TextButton(onClick = {
                        clipboard.getText()?.text?.takeIf { it.isNotBlank() }
                            ?.let { onClientIdChange(LoginHelp.normalizeClientId(it)) }
                    }) { Text("Colar") }
                },
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Redirect URI: ${TidalAuthCoordinator.REDIRECT_URI}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = {
                    clipboard.setText(AnnotatedString(TidalAuthCoordinator.REDIRECT_URI))
                }) { Text("Copiar") }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.connected) {
                Text(
                    "Sua conta TIDAL está conectada. A sessão renova sozinha.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = onDisconnect) { Text("Desconectar") }
            } else {
                Button(onClick = onConnect, enabled = state.clientId.isNotBlank() && !state.connecting) {
                    Text(if (state.connecting) "Aguardando login…" else "Entrar no TIDAL")
                }
                TextButton(onClick = { showHelp = !showHelp }) { Text(if (showHelp) "Ocultar ajuda" else "Como obter") }
            }
        }
        if (showHelp && !state.connected) {
            Spacer(Modifier.height(8.dp))
            Text(
                "1. Entre em developer.tidal.com com sua conta TIDAL e crie um app.\n" +
                    "2. Em Redirect URIs, adicione: ${TidalAuthCoordinator.REDIRECT_URI}\n" +
                    "3. Marque os escopos de playlists (playlists.read e playlists.write).\n" +
                    "4. Copie o Client ID e cole aqui. O login abre a página oficial do TIDAL; " +
                    "o Zero Player nunca vê sua senha.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onOpenDeveloperSite) { Text("Abrir developer.tidal.com") }
        }
    }
}

@Composable
private fun MatchRow(
    match: TrackMatch,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val tidal = match.tidal ?: match.alternatives.firstOrNull()
    val statusText =
        when (match.status) {
            MatchStatus.MATCHED -> "OK"
            MatchStatus.REVIEW -> "Revisar"
            MatchStatus.NOT_FOUND -> "Não encontrada"
        }
    val statusColor =
        when (match.status) {
            MatchStatus.MATCHED -> MaterialTheme.colorScheme.primary
            MatchStatus.REVIEW -> MaterialTheme.colorScheme.tertiary
            MatchStatus.NOT_FOUND -> MaterialTheme.colorScheme.error
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${match.source.position + 1}. ${match.source.title}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                match.source.artists.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (tidal != null) {
                Text(
                    "TIDAL: ${tidal.fullTitle} — ${tidal.artists.joinToString(", ")} • ${tidal.bestQuality}",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (match.notes.isNotEmpty() && match.status != MatchStatus.MATCHED) {
                Text(
                    match.notes.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(statusText, style = MaterialTheme.typography.labelMedium, color = statusColor, fontWeight = FontWeight.Bold)
            Text(
                "${(match.confidence * 100).toInt()}% • ${if (match.method == MatchMethod.ISRC) "ISRC" else "busca"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}
