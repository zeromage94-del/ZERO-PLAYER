package moe.rukamori.archivetune.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.download.LibraryReport
import moe.rukamori.archivetune.download.LibraryScanner
import moe.rukamori.archivetune.ui.component.ActionPromptDialog
import moe.rukamori.archivetune.ui.component.PreferenceEntry
import moe.rukamori.archivetune.ui.component.PreferenceGroup
import moe.rukamori.archivetune.ui.component.SwitchPreference
import moe.rukamori.archivetune.constants.FlacDownloadChargingOnlyKey
import moe.rukamori.archivetune.constants.FlacDownloadWifiOnlyKey
import moe.rukamori.archivetune.utils.rememberPreference

/** "Verificar biblioteca": duplicatas, arquivos quebrados e resumo de qualidade dos FLAC baixados. */
@Composable
fun LibraryCheckSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember(context) { LibraryScanner(context.applicationContext) }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<LibraryReport?>(null) }
    var progress by remember { mutableStateOf("") }

    val (wifiOnly, onWifiOnly) = rememberPreference(FlacDownloadWifiOnlyKey, false)
    val (chargingOnly, onChargingOnly) = rememberPreference(FlacDownloadChargingOnlyKey, false)
    PreferenceGroup(title = "Downloads FLAC") {
        item {
            SwitchPreference(
                title = { Text("Baixar só no Wi-Fi") },
                description = "Downloads esperam uma rede sem limite de dados.",
                icon = { Icon(painterResource(R.drawable.download), contentDescription = null) },
                checked = wifiOnly,
                onCheckedChange = onWifiOnly,
            )
        }
        item {
            SwitchPreference(
                title = { Text("Baixar só carregando") },
                description = "Útil para baixar playlists grandes à noite.",
                icon = { Icon(painterResource(R.drawable.download), contentDescription = null) },
                checked = chargingOnly,
                onCheckedChange = onChargingOnly,
            )
        }
    }

    PreferenceGroup(title = "Verificação da biblioteca") {
        item {
            PreferenceEntry(
                title = { Text(if (running) "Verificando…" else "Verificar biblioteca") },
                description = "Procura faixas repetidas, arquivos vazios ou corrompidos e mostra a qualidade real de cada FLAC. Nada é apagado.",
                icon = { Icon(painterResource(R.drawable.manage_search), contentDescription = null) },
                isEnabled = !running,
                onClick = {
                    running = true
                    scope.launch {
                        report = runCatching { scanner.scan() }.getOrNull()
                        running = false
                        if (report == null) {
                            Toast.makeText(context, "Não foi possível ler a pasta de downloads", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
        }
        item {
            PreferenceEntry(
                title = { Text(if (running && progress.isNotEmpty()) "Analisando $progress…" else "Procurar FLAC falso (lento)") },
                description = "Analisa o espectro de cada faixa, como a versão PC: FLAC com corte abaixo de ~17 kHz provavelmente veio de MP3/AAC convertido.",
                icon = { Icon(painterResource(R.drawable.manage_search), contentDescription = null) },
                isEnabled = !running,
                onClick = {
                    running = true
                    scope.launch {
                        report = runCatching {
                            scanner.spectral(scanner.scan()) { d, t -> progress = "$d/$t" }
                        }.getOrNull()
                        running = false
                        progress = ""
                        if (report == null) {
                            Toast.makeText(context, "Não foi possível ler a pasta de downloads", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
        }
    }

    val current = report ?: return
    val review = current.toReview
    ActionPromptDialog(
        title = "Resultado da verificação",
        onDismiss = { report = null },
        onCancel = { report = null },
        onConfirm = {
            if (review.isEmpty()) {
                report = null
            } else {
                scope.launch {
                    val moved = scanner.quarantine(review)
                    Toast.makeText(context, "$moved arquivo(s) movido(s) para \"_Revisar (Zero Player)\"", Toast.LENGTH_LONG).show()
                    report = null
                }
            }
        },
        content = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("${current.tracks.size} faixas FLAC verificadas", style = MaterialTheme.typography.titleSmall)
                current.qualitySummary.forEach { (label, n) -> Text("• $label: $n") }
                Text(" ")
                Text("Repetidas: ${current.duplicates.size} grupo(s)", style = MaterialTheme.typography.titleSmall)
                current.duplicates.take(30).forEach { g -> Text("• " + g.joinToString("  ⇄  ") { it.path.substringAfterLast('/') }) }
                Text(" ")
                Text("Com problema: ${current.broken.size}", style = MaterialTheme.typography.titleSmall)
                current.broken.take(30).forEach { Text("• ${it.path} — ${problemLabel(it.problem)}") }
                if (current.spectralChecked > 0) {
                    Text(" ")
                    Text("Possível FLAC falso: ${current.suspicious.size} de ${current.spectralChecked}", style = MaterialTheme.typography.titleSmall)
                    current.suspicious.take(30).forEach { (t, r) -> Text("• ${t.path.substringAfterLast('/')} — ${r.verdict}") }
                }
                Text(" ")
                Text(
                    if (review.isEmpty()) "Tudo certo, nada para revisar."
                    else "Confirmar move ${review.size} arquivo(s) para a pasta \"_Revisar (Zero Player)\" (mantém a melhor cópia de cada repetida).",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}

private fun problemLabel(p: moe.rukamori.archivetune.download.LibraryCheck.Problem): String = when (p) {
    moe.rukamori.archivetune.download.LibraryCheck.Problem.EMPTY -> "vazio"
    moe.rukamori.archivetune.download.LibraryCheck.Problem.TOO_SMALL -> "pequeno demais (download interrompido?)"
    moe.rukamori.archivetune.download.LibraryCheck.Problem.NOT_FLAC -> "não é FLAC de verdade"
    moe.rukamori.archivetune.download.LibraryCheck.Problem.BAD_STREAMINFO -> "cabeçalho FLAC inválido"
    moe.rukamori.archivetune.download.LibraryCheck.Problem.OK -> "ok"
}
