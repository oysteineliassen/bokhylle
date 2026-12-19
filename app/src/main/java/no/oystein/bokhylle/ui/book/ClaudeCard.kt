package no.oystein.bokhylle.ui.book

import no.oystein.bokhylle.data.synlig
import no.oystein.bokhylle.claude.estimate
import no.oystein.bokhylle.claude.forPage
import no.oystein.bokhylle.claude.DrawWorker
import no.oystein.bokhylle.claude.ClaudeDraw
import kotlinx.coroutines.flow.map
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.oystein.bokhylle.app
import no.oystein.bokhylle.claude.ClaudeModel
import no.oystein.bokhylle.claude.formatUsd
import no.oystein.bokhylle.data.Book
import no.oystein.bokhylle.data.ClaudeJob
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.data.UsageTotal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Status for Claude-analysen av boka, valg av modell og sending med kostnadsestimat. */
@Composable
fun ClaudeCard(book: Book, pages: List<Page>, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val jobs by app.db.claude().observeOpenJobs(book.id).collectAsState(initial = emptyList<ClaudeJob>())
    val usage by app.db.claude().observeBookTotal(book.id).collectAsState(initial = UsageTotal(0, 0, 0.0))
    val model = ClaudeModel.of(book.claudeModell)
    var confirm by remember { mutableStateOf<List<Page>?>(null) }

    val ready = pages.filter { it.synlig }
    val done = ready.count { it.blocksJson != null }
    val waiting = jobs.flatMap { j -> j.sideIder.split(',').mapNotNull { it.toLongOrNull() } }.toSet()
    val missing = ready.filter { it.blocksJson == null && it.id !in waiting }
    val flagged = ready.filter { it.flagget && it.id !in waiting }
    val failed = ready.count { it.trengerClaude }

    // Mens bokskjermen er åpen og noe venter hos Claude: sjekk hvert minutt, så resultatet vises med en gang det er klart.
    val anyWaiting = jobs.isNotEmpty()
    LaunchedEffect(anyWaiting) {
        while (anyWaiting) {
            app.claude.checkNow()
            delay(60_000)
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Claude-analyse", style = MaterialTheme.typography.titleMedium)
            if (!app.claude.hasKey) {
                Text(
                    "Legg inn en API-nøkkel i Innstillinger for å få riktige avsnitt, faktabokser, figurer og fotnoter, " +
                        "eller analyser sidene i en chat (under). Nå brukes tekstgjenkjenningen på telefonen.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onOpenSettings) { Text("Åpne innstillinger") }
                return@Column
            }
            Text("$done av ${pages.size} sider er analysert av Claude.", style = MaterialTheme.typography.bodyMedium)
            if (waiting.isNotEmpty()) {
                val since = jobs.minOf { it.opprettet }
                Text(
                    "${waiting.size} sider venter hos Claude (sendt kl. ${SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(since))}). " +
                        "Batcher tar vanligvis noen minutter, men kan ta opptil et døgn. Teksten fra telefonen vises så lenge.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (failed > 0) {
                Text("$failed sider kunne ikke analyseres (feil eller ikke nett) og bruker teksten fra telefonen.", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ClaudeModel.CHOICES.forEach { m ->
                    FilterChip(
                        selected = m.id == model.id,
                        onClick = { scope.launch { app.repo.updateBook(book.copy(claudeModell = m.id)) } },
                        label = { Text(m.name.removePrefix("Claude ")) },
                    )
                }
            }
            Text(model.description, style = MaterialTheme.typography.bodySmall)
            var confirmAuto by remember { mutableStateOf(false) }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.Switch(
                    checked = book.claudeAuto,
                    onCheckedChange = { on ->
                        if (on) confirmAuto = true
                        else scope.launch { app.repo.updateBook(book.copy(claudeAuto = false)) }
                    },
                )
                Text("  Send nye opplastinger automatisk", style = MaterialTheme.typography.bodyMedium)
            }
            if (confirmAuto) {
                AlertDialog(
                    onDismissRequest = { confirmAuto = false },
                    title = { Text("Send nye sider automatisk?") },
                    text = {
                        Text(
                            "Hver gang du legger inn sider, sendes de til Claude som egen batch. Sidene du allerede har lagt inn, " +
                                "kan leses mens resten mangler. Anslått kostnad med ${model.name}: " +
                                (
                                    if (model.isAuto) {
                                        "${formatUsd(ClaudeModel.HAIKU.estimate(1, batch = true))} per tekstside, " +
                                            "${formatUsd(ClaudeModel.SONNET.estimate(1, batch = true))} per side med figurer o.l."
                                    } else {
                                        "${formatUsd(model.estimate(1, batch = true))} per side (${formatUsd(model.estimate(100, batch = true))} per 100 sider)."
                                    }
                                    ),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmAuto = false
                            scope.launch { app.repo.updateBook(book.copy(claudeAuto = true)) }
                        }) { Text("Slå på") }
                    },
                    dismissButton = { TextButton(onClick = { confirmAuto = false }) { Text("Avbryt") } },
                )
            }
            if (missing.isNotEmpty()) {
                Button(onClick = { confirm = missing }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (done == 0) "Send boka til Claude (${missing.size} sider)" else "Send resten (${missing.size} sider)")
                }
            }
            if (flagged.isNotEmpty()) {
                OutlinedButton(onClick = { confirm = flagged }, modifier = Modifier.fillMaxWidth()) {
                    Text("Bare flaggede sider (${flagged.size})")
                }
            }
            if (missing.isEmpty() && done > 0) {
                OutlinedButton(onClick = { confirm = ready.filter { it.id !in waiting } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Analyser hele boka på nytt")
                }
            }
            DrawFiguresRow(book, pages, if (model.isAuto) ClaudeModel.SONNET else model)
            if (usage.kostnadUsd > 0) {
                Text("Brukt på denne boka: ${formatUsd(usage.kostnadUsd)}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    confirm?.let { list ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Sende ${list.size} sider til Claude?") },
            text = {
                Text(
                    (
                        if (model.isAuto) {
                            val strong = list.count { model.forPage(it) == ClaudeModel.SONNET }
                            "Modell: Auto – $strong sider med figurer, faktabokser o.l. får Sonnet, ${list.size - strong} tekstsider får Haiku.\n"
                        } else "Modell: ${model.name}\n"
                        ) +
                        "Anslått kostnad: ca. ${formatUsd(model.estimate(list, batch = true))} (batch med halv pris).\n\n" +
                        "Sidebildene sendes til Anthropic. Det faktiske forbruket vises etterpå her og i Innstillinger.",
                )
            },
            confirmButton = {
                TextButton(onClick = { app.claude.submitBook(book.id, list.map { it.id }); confirm = null }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Avbryt") } },
        )
    }
}

/** «Tegn diagrammene på nytt»: alle figurer i boka tegnes som rene vektortegninger (fotografier hoppes over). */
@Composable
private fun DrawFiguresRow(book: Book, pages: List<Page>, model: ClaudeModel) {
    val context = LocalContext.current
    val candidates = remember(pages) { DrawWorker.candidates(context, pages) }
    val info by remember(book.id) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(DrawWorker.bookWorkName(book.id)).map { it.firstOrNull() }
    }.collectAsState(initial = null)
    var ask by remember { mutableStateOf(false) }
    val state = info?.state
    when {
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.ENQUEUED -> {
            val p = info?.progress
            Text(
                "Tegner figurer på nytt: ${p?.getInt(DrawWorker.KEY_DONE, 0) ?: 0} av ${p?.getInt(DrawWorker.KEY_TOTAL, 0) ?: 0}" +
                    (if (state == WorkInfo.State.ENQUEUED) " (venter på nett)" else ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        candidates > 0 -> {
            OutlinedButton(onClick = { ask = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Tegn diagrammene på nytt ($candidates figurer)")
            }
            if (state == WorkInfo.State.SUCCEEDED) {
                Text("Sist: ${info?.outputData?.getInt(DrawWorker.KEY_DRAWN, 0) ?: 0} figurer tegnet på nytt.", style = MaterialTheme.typography.bodySmall)
            }
        }
        state == WorkInfo.State.SUCCEEDED -> Text(
            "${info?.outputData?.getInt(DrawWorker.KEY_DRAWN, 0) ?: 0} figurer er tegnet på nytt. Trykk på en figur i leseren for å bytte tilbake til fotoet.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Tegne $candidates figurer på nytt?") },
            text = {
                Text(
                    "Claude tegner diagrammer, grafer og enkle tegninger som rene vektortegninger. Fotografier og " +
                        "detaljerte illustrasjoner hoppes over og beholdes som foto.\n\n" +
                        "Modell: ${model.name}. Anslått kostnad: opptil ca. ${formatUsd(ClaudeDraw.estimate(model, candidates))} " +
                        "(${formatUsd(ClaudeDraw.estimate(model, 1))} per figur).\n\n" +
                        "Tegningene tas i bruk med en gang. Fotoene tas vare på: trykk på en figur i leseren og velg " +
                        "«Bruk fotoet igjen» for å bytte tilbake.",
                )
            },
            confirmButton = { TextButton(onClick = { DrawWorker.book(context, book.id); ask = false }) { Text("Tegn") } },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Avbryt") } },
        )
    }
}
