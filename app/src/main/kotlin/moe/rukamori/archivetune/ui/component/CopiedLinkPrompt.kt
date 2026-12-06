package moe.rukamori.archivetune.ui.component

import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.view.textclassifier.TextClassifier
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.constants.DetectCopiedLinksKey
import moe.rukamori.archivetune.utils.CopiedLinks
import moe.rukamori.archivetune.utils.rememberPreference

private const val PROMPT_VISIBLE_MS = 12_000L

/**
 * When the app regains focus with a YouTube / YouTube Music link on the clipboard, offers to open it.
 *
 * Privacy: each clip is looked at once (by its timestamp). On Android 12+ the system's own
 * classification is checked first, so plain text that is not a link is never read.
 * Can be turned off in Settings › Privacy.
 */
@Composable
fun CopiedLinkPrompt(
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val enabled by rememberPreference(DetectCopiedLinksKey, defaultValue = true)
    val focused = LocalWindowInfo.current.isWindowFocused
    var found by remember { mutableStateOf<CopiedLinks.Found?>(null) }
    var lastSeen by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(focused, enabled) {
        if (!focused || !enabled) return@LaunchedEffect
        delay(300) // the clipboard is readable only once the window really has focus
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return@LaunchedEffect
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return@LaunchedEffect
        if (!desc.hasMimeType("text/*")) return@LaunchedEffect
        val stamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) desc.timestamp.toString() else ""
        if (stamp.isNotEmpty() && stamp == lastSeen) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            desc.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
            desc.getConfidenceScore(TextClassifier.TYPE_URL) < 0.5f
        ) {
            lastSeen = stamp
            return@LaunchedEffect
        }
        val text = runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()
        val key = stamp.ifEmpty { text.orEmpty() }
        if (key.isEmpty() || key == lastSeen) return@LaunchedEffect
        lastSeen = key
        found = CopiedLinks.find(text)
    }

    LaunchedEffect(found) {
        if (found != null) {
            delay(PROMPT_VISIBLE_MS)
            found = null
        }
    }

    val current = found
    AnimatedVisibility(
        visible = current != null,
        modifier = modifier,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        val label = when (current?.kind) {
            CopiedLinks.Kind.PLAYLIST -> stringResource(R.string.copied_link_playlist)
            CopiedLinks.Kind.ALBUM -> stringResource(R.string.copied_link_album)
            CopiedLinks.Kind.ARTIST -> stringResource(R.string.copied_link_artist)
            else -> stringResource(R.string.copied_link_song)
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Icon(painterResource(R.drawable.link), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = {
                    val url = current?.url
                    found = null
                    if (url != null) onOpen(url)
                }) { Text(stringResource(R.string.copied_link_open)) }
                IconButton(onClick = { found = null }) {
                    Icon(painterResource(R.drawable.close), contentDescription = stringResource(R.string.copied_link_dismiss))
                }
            }
        }
    }
}
