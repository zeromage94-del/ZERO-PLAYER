package moe.rukamori.archivetune.ui.menu

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.playlistcopy.PlaylistCopySource
import moe.rukamori.archivetune.playlistcopy.PlaylistDownloadCopyManager
import moe.rukamori.archivetune.ui.component.DefaultDialog
import javax.inject.Inject

@HiltViewModel
class PlaylistDownloadCopyViewModel
    @Inject
    constructor(
        val manager: PlaylistDownloadCopyManager,
    ) : ViewModel()

private const val MAX_LISTED_SONGS = 400

/**
 * "Copiar playlist para Downloads": escolhe playlist inteira ou músicas específicas, mostra o progresso
 * geral e os totais (baixadas, ignoradas, indisponíveis, com erro) e abre a cópia ao terminar.
 */
@Composable
fun PlaylistDownloadCopyDialog(
    source: PlaylistCopySource,
    name: String,
    songs: List<Song>,
    onDismiss: () -> Unit,
    onOpenPlaylist: ((String) -> Unit)? = null,
    viewModel: PlaylistDownloadCopyViewModel = hiltViewModel(),
) {
    val manager = viewModel.manager
    val state by manager.state.collectAsStateWithLifecycle()
    var chooseSongs by remember { mutableStateOf(false) }
    var selected by remember(songs) { mutableStateOf(songs.map { it.id }.toSet()) }

    val close = {
        manager.dismiss()
        onDismiss()
    }

    DefaultDialog(
        onDismiss = close,
        title = { Text(stringResource(R.string.copy_playlist_to_downloads)) },
        contentScrollable = true,
        horizontalAlignment = Alignment.Start,
        buttons = {
            when (val st = state) {
                PlaylistDownloadCopyManager.State.Idle -> {
                    TextButton(onClick = close) { Text(stringResource(R.string.cancel_button)) }
                    TextButton(
                        enabled = !chooseSongs || selected.isNotEmpty(),
                        onClick = { manager.start(source, name, if (chooseSongs) selected else null) },
                    ) { Text(stringResource(R.string.copy_to_downloads_start)) }
                }
                is PlaylistDownloadCopyManager.State.Copying ->
                    TextButton(onClick = close) { Text(stringResource(R.string.close_dialog)) }
                is PlaylistDownloadCopyManager.State.Downloading -> {
                    if (!st.finished) {
                        TextButton(onClick = manager::cancel) { Text(stringResource(R.string.copy_to_downloads_cancel)) }
                        if (st.paused) {
                            TextButton(onClick = manager::resume) { Text(stringResource(R.string.copy_to_downloads_resume)) }
                        } else {
                            TextButton(onClick = manager::pause) { Text(stringResource(R.string.copy_to_downloads_pause)) }
                        }
                    } else if (st.progress.failed > 0) {
                        TextButton(onClick = manager::resume) { Text(stringResource(R.string.retry)) }
                    }
                    if (onOpenPlaylist != null) {
                        TextButton(onClick = {
                            val id = st.playlistId
                            close()
                            onOpenPlaylist(id)
                        }) { Text(stringResource(R.string.copy_to_downloads_open)) }
                    }
                    TextButton(onClick = close) { Text(stringResource(R.string.close_dialog)) }
                }
                is PlaylistDownloadCopyManager.State.Failure -> {
                    TextButton(onClick = { manager.start(source, name, if (chooseSongs) selected else null) }) {
                        Text(stringResource(R.string.retry))
                    }
                    TextButton(onClick = close) { Text(stringResource(R.string.close_dialog)) }
                }
            }
        },
    ) {
        when (val st = state) {
            PlaylistDownloadCopyManager.State.Idle -> {
                Text(
                    stringResource(R.string.copy_to_downloads_description),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                ChoiceRow(stringResource(R.string.copy_to_downloads_whole, songs.size), !chooseSongs) { chooseSongs = false }
                if (songs.isNotEmpty()) {
                    ChoiceRow(stringResource(R.string.copy_to_downloads_choose), chooseSongs) { chooseSongs = true }
                }
                if (chooseSongs) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.copy_to_downloads_selected, selected.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row {
                            TextButton(onClick = { selected = songs.map { it.id }.toSet() }) {
                                Text(stringResource(R.string.copy_to_downloads_select_all))
                            }
                            TextButton(onClick = { selected = emptySet() }) {
                                Text(stringResource(R.string.copy_to_downloads_select_none))
                            }
                        }
                    }
                    songs.distinctBy { it.id }.take(MAX_LISTED_SONGS).forEach { song ->
                        val checked = song.id in selected
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { selected = if (checked) selected - song.id else selected + song.id }
                                    .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { c ->
                                selected = if (c) selected + song.id else selected - song.id
                            })
                            Text(
                                text = song.song.title + song.artists.joinToString(prefix = " · ") { it.name }.takeIf { song.artists.isNotEmpty() }.orEmpty(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }

            is PlaylistDownloadCopyManager.State.Copying -> {
                Text(stringResource(R.string.copy_to_downloads_copying))
                Spacer(Modifier.height(12.dp))
                val p = st.progress
                if (p.total > 0) {
                    LinearProgressIndicator(progress = { p.completed.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            is PlaylistDownloadCopyManager.State.Downloading -> {
                val p = st.progress
                Text(
                    text = when {
                        st.cancelled -> stringResource(R.string.copy_to_downloads_cancelled)
                        st.finished -> stringResource(R.string.copy_to_downloads_finished)
                        else -> stringResource(R.string.copy_to_downloads_progress, p.completed + p.failed + p.unavailable, p.total)
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Stat(stringResource(R.string.copy_to_downloads_done, p.completed))
                if (!st.finished) Stat(stringResource(R.string.copy_to_downloads_downloading, p.downloading, p.queued))
                if (p.paused > 0) Stat(stringResource(R.string.copy_to_downloads_paused_count, p.paused))
                Stat(stringResource(R.string.copy_to_downloads_skipped, st.plan.skippedStored))
                if (st.plan.redownloads > 0) Stat(stringResource(R.string.copy_to_downloads_redownload, st.plan.redownloads))
                if (st.plan.skippedLocal > 0) Stat(stringResource(R.string.copy_to_downloads_local, st.plan.skippedLocal))
                if (p.unavailable > 0) Stat(stringResource(R.string.copy_to_downloads_unavailable, p.unavailable))
                if (p.failed > 0) Stat(stringResource(R.string.copy_to_downloads_errors, p.failed))
                if (st.plan.duplicatesRemoved > 0) Stat(stringResource(R.string.copy_to_downloads_duplicates, st.plan.duplicatesRemoved))
                if (st.copyFailures.isNotEmpty()) Stat(stringResource(R.string.copy_to_downloads_not_copied, st.copyFailures.size))
                if (!st.finished) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.copy_to_downloads_background),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            is PlaylistDownloadCopyManager.State.Failure -> {
                Text(stringResource(R.string.copy_to_downloads_failed), color = MaterialTheme.colorScheme.error)
                if (st.failed.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    st.failed.take(5).forEach { f ->
                        Text("${f.title} — ${f.artist}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Stat(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
}
