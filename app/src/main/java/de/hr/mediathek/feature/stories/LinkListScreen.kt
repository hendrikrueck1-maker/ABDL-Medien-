package de.hr.mediathek.feature.stories

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.hr.mediathek.core.ui.glassCardColors
import de.hr.mediathek.core.ui.theme.LocalAppColors
import de.hr.mediathek.data.db.JobStatus
import de.hr.mediathek.data.db.StoryCategory
import de.hr.mediathek.data.story.web.LinkImportState
import de.hr.mediathek.data.story.web.LinkImportStore
import de.hr.mediathek.data.story.web.CollectState
import de.hr.mediathek.data.story.web.SourceKind
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

private const val MAX_FAILED_SHOWN = 100
private const val PREVIEW_LINKS = 20

/** Viele Links auf einmal importieren. Läuft als Hintergrundauftrag mit Benachrichtigung weiter. */
@Composable
fun LinkListScreen(onBack: () -> Unit, viewModel: LinkListViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    val collect by viewModel.collect.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val c = LocalAppColors.current
    val active = job != null
    val showResult = !active && progress.total > 0

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Zurück bricht nichts ab: der Auftrag läuft im Hintergrund weiter.
            TextButton(onClick = onBack) { Text("← Zurück") }
            Text("Link-Liste importieren", style = MaterialTheme.typography.titleLarge)
        }

        if (active) {
            Card(colors = glassCardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val waiting = job?.status == JobStatus.QUEUED
                    Text(
                        if (waiting) "Wartet auf den Start … (${progress.done} von ${progress.total})" else "${progress.done} von ${progress.total}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(progress = { if (progress.total == 0) 0f else progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
                    if (progress.current.isNotEmpty()) {
                        Text(progress.current, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = c.onCardVariant)
                    }
                    Counts(progress)
                    progress.message?.let { Text("ⓘ $it", style = MaterialTheme.typography.bodySmall, color = c.gold) }
                    Text(
                        "Läuft im Hintergrund weiter (Benachrichtigung), auch wenn du die Seite oder die App verlässt.",
                        style = MaterialTheme.typography.bodySmall, color = c.onCardVariant,
                    )
                    OutlinedButton(onClick = viewModel::cancel) { Text("Anhalten") }
                }
            }
        }

        if (showResult) {
            Card(colors = glassCardColors(MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (progress.unfinished) "Angehalten: ${progress.done} von ${progress.total} Links bearbeitet"
                        else "Fertig: ${progress.total} Links bearbeitet",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Counts(progress)
                    progress.message?.let { Text("ⓘ $it", style = MaterialTheme.typography.bodySmall, color = c.gold) }
                    if (progress.unfinished) Button(onClick = viewModel::resume, modifier = Modifier.fillMaxWidth()) { Text("Fortsetzen") }
                }
            }
            if (progress.failed.isNotEmpty()) {
                Text("Nicht geklappt (${progress.failed.size}):", style = MaterialTheme.typography.titleSmall)
                for (f in progress.failed.take(MAX_FAILED_SHOWN)) {
                    Text("${f.url}\n→ ${f.reason}", style = MaterialTheme.typography.bodySmall, color = c.warnung)
                }
                if (progress.failed.size > MAX_FAILED_SHOWN) Text("… und ${progress.failed.size - MAX_FAILED_SHOWN} weitere", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::retryFailed) { Text("Noch einmal versuchen") }
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(viewModel.failedLinksText())) }) { Text("Kopieren") }
                }
            }
            OutlinedButton(onClick = viewModel::reset, modifier = Modifier.fillMaxWidth()) { Text("Ergebnis schließen, neue Liste") }
        }

        if (!active && !showResult) InputPart(state, collect, viewModel)
    }
}

@Composable
private fun InputPart(state: LinkListUi, collect: CollectState, viewModel: LinkListViewModel) {
    val c = LocalAppColors.current
    var help by remember { mutableStateOf(false) }
    Card(colors = glassCardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. Adressen eintragen und sammeln", style = MaterialTheme.typography.titleSmall)
            Text(
                "Ein Feld für alle Seiten: eine Adresse pro Zeile. Die App erkennt selbst, ob es eine Übersicht ist (dann liest sie alle Seiten " +
                    "durch) oder eine einzelne Geschichte (die kommt direkt in die Liste).",
                style = MaterialTheme.typography.bodySmall,
                color = c.onCardVariant,
            )
            TextButton(onClick = { help = !help }) { Text(if (help) "▾ Welche Seiten gehen?" else "▸ Welche Seiten gehen?") }
            if (help) {
                for ((name, how) in SUPPORTED) {
                    Text("• $name", style = MaterialTheme.typography.labelLarge)
                    Text(how, style = MaterialTheme.typography.bodySmall, color = c.onCardVariant, modifier = Modifier.padding(start = 12.dp))
                }
            }
            OutlinedTextField(
                value = state.input,
                onValueChange = viewModel::setInput,
                label = { Text("Adressen – eine pro Zeile") },
                minLines = 3,
                maxLines = 8,
                enabled = !collect.running,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(checked = state.onlyNew, onCheckedChange = viewModel::setOnlyNew, enabled = !collect.running)
                Text("Nur neue Geschichten: schon importierte (auch im Papierkorb) gar nicht erst übernehmen", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
            if (state.onlyNew) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Switch(checked = state.skipPurged, onCheckedChange = viewModel::setSkipPurged, enabled = !collect.running)
                    Text("Endgültig gelöschte auch nicht wieder holen", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
            }
            if (collect.running) {
                Text(
                    "Adresse ${collect.line} von ${collect.lines} · ${collect.current.removePrefix("https://").removePrefix("http://")}",
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    (if (collect.pages > 0) "Seite ${collect.pages} gelesen · " else "") + "${collect.found} Links gefunden",
                    style = MaterialTheme.typography.bodySmall,
                )
                collect.waiting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.gold) }
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                // Links ausgerichtet wegen der Bedienung mit der linken Hand.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                    OutlinedButton(onClick = viewModel::cancelCollect) { Text("Abbrechen") }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start)) {
                    Button(onClick = viewModel::collectAll, enabled = state.input.isNotBlank()) { Text("Sammeln") }
                    if (collect.results.isNotEmpty() || collect.summary != null) TextButton(onClick = viewModel::clearCollectResult) { Text("Ergebnis ausblenden") }
                }
            }
            for (r in collect.results) {
                val name = r.site + if (r.kind != SourceKind.UNKNOWN && r.kind != SourceKind.STORY) " · ${r.kind.label}" else ""
                val text = when {
                    r.problem != null && r.found == 0 -> "✗ $name: ${r.problem}"
                    r.kind == SourceKind.STORY -> if (r.added > 0) "✓ $name: Geschichte übernommen" else "• $name: schon in der App oder in der Liste"
                    else -> "✓ $name: ${r.found} gefunden, ${r.added} neu" + (if (r.known > 0) ", ${r.known} schon in der App" else "") +
                        (r.problem?.let { " – $it" } ?: "")
                }
                Text(text, style = MaterialTheme.typography.bodySmall, color = if (r.problem != null && r.found == 0) c.warnung else Color.Unspecified)
            }
            collect.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.gold) }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.gold) }
        }
    }

    Card(colors = glassCardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "2. " + if (state.links.size == 1) "1 Link in der Liste" else "${state.links.size} Links in der Liste",
                style = MaterialTheme.typography.titleSmall,
            )
            for (l in state.links.take(PREVIEW_LINKS)) {
                Text(l, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = c.onCardVariant)
            }
            if (state.links.size > PREVIEW_LINKS) Text("… und ${state.links.size - PREVIEW_LINKS} weitere", style = MaterialTheme.typography.bodySmall)
            if (state.links.isNotEmpty()) TextButton(onClick = viewModel::clearLinks) { Text("Liste leeren") }
        }
    }
    Text("Kategorie für alle:", style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (cat in StoryCategory.entries) {
            FilterChip(selected = state.category == cat, onClick = { viewModel.setCategory(cat) }, label = { Text(categoryLabel(cat)) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(checked = state.skipShort, onCheckedChange = viewModel::setSkipShort)
        Text(
            "Kurze Beiträge auslassen (unter ${LinkImportStore.DEFAULT_MIN_CHARS} Zeichen, z. B. „Danke für die Kommentare“)",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
    Button(onClick = viewModel::start, enabled = state.links.isNotEmpty() && !collect.running, modifier = Modifier.fillMaxWidth()) {
        Text("3. " + if (state.links.size == 1) "1 Link im Hintergrund importieren" else "${state.links.size} Links im Hintergrund importieren")
    }
}

/** Hilfe: unterstützte Seiten und was man einträgt. */
private val SUPPORTED = listOf(
    "Foren (vBulletin, z. B. wb-community.com)" to "Übersicht eines Forum-Bereichs (Liste der Themen) oder ein einzelnes Thema.",
    "WordPress-Seiten (z. B. windelgeschichten.org)" to "Startseite, Kategorie oder Schlagwort mit Beitragskarten – oder ein einzelner Beitrag.",
    "Blogger (blogspot.com oder eigene Adresse)" to "Startseite, Label-Seite (nur dieses Label) oder ein einzelner Beitrag.",
    "Archive of Our Own (archiveofourown.org)" to "Werke eines Autors, Serie, Schlagwort, Suche, Sammlung oder Lesezeichen – oder ein einzelnes Werk (alle Kapitel). " +
        "Werke nur für angemeldete Nutzer: vorher unter „Von Webseite holen“ bei AO3 anmelden.",
    "Wattpad (wattpad.com)" to "Profil (/user/name), Leseliste (/list/…) oder eine Geschichte bzw. ein Teil (holt alle Teile).",
    "DeviantArt (Literatur)" to "Profil, Galerie, Galerie-Ordner oder Favoriten – nur Literatur wird übernommen – oder ein einzelnes Werk. " +
        "Werke für Erwachsene: vorher unter „Von Webseite holen“ bei DeviantArt anmelden.",
    "Andere Seiten" to "Einfach probieren: Die App erkennt Übersichten mit Beitragslinks und einzelne Artikel.",
)

@Composable
private fun Counts(s: LinkImportState) {
    Text(
        "Neu: ${s.created} · Aktualisiert: ${s.updated} · Schon vorhanden: ${s.skipped} · Gleicher Text: ${s.duplicates} · " +
            "Kurz ausgelassen: ${s.tooShort} · Fehler: ${s.failed.size}",
        style = MaterialTheme.typography.bodySmall,
    )
}
