package de.hr.mediathek.feature.stories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.hr.mediathek.core.AppScope
import de.hr.mediathek.data.db.JobEntity
import de.hr.mediathek.data.db.StoryCategory
import de.hr.mediathek.data.story.web.LinkImportState
import de.hr.mediathek.data.story.web.LinkImportStore
import de.hr.mediathek.data.story.web.CollectState
import de.hr.mediathek.data.story.web.LinkCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Eingabe-Seite der Link-Liste (vor dem Start). Die Liste selbst steht als Liste im Zustand, nicht als großer Text. */
data class LinkListUi(
    /** Gesammelte bzw. eingefügte Links (noch nicht gestartet). */
    val links: List<String> = emptyList(),
    /** Adressen zum Sammeln, eine pro Zeile (Übersichten oder einzelne Geschichten). */
    val input: String = "",
    val category: StoryCategory = StoryCategory.MIXED,
    val skipShort: Boolean = true,
    /** Schon importierte Geschichten gar nicht erst in die Liste übernehmen. */
    val onlyNew: Boolean = true,
    /** Auch endgültig gelöschte Geschichten nicht wieder holen. */
    val skipPurged: Boolean = true,
    val message: String? = null,
)

/**
 * Viele Links nacheinander importieren – als Hintergrundauftrag mit Benachrichtigung. Läuft weiter, wenn die Seite oder
 * die App verlassen wird; nach einer Unterbrechung geht es an der gespeicherten Stelle weiter.
 */
@HiltViewModel
class LinkListViewModel @Inject constructor(
    private val store: LinkImportStore,
    private val collector: LinkCollector,
    private val scheduler: de.hr.mediathek.core.jobs.JobScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(LinkListUi(links = store.draft(), category = store.state.value.category, skipShort = store.state.value.minChars > 0))
    val state: StateFlow<LinkListUi> = _state

    /** Fortschritt des Hintergrundauftrags (auch nach Neustart der App). */
    val progress: StateFlow<LinkImportState> = store.state

    /** Fortschritt des Sammelns (läuft auch weiter, wenn die Seite verlassen wird). */
    val collect: StateFlow<CollectState> = collector.state

    /** Aktiver Auftrag (eingereiht, läuft oder pausiert); null = keiner. */
    val job: StateFlow<JobEntity?> = scheduler.observeLinkImportJob().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // Nach dem Sammeln die Liste neu lesen (der Sammler schreibt direkt in den Entwurf).
        viewModelScope.launch {
            collector.state.map { it.running to it.results.size }.distinctUntilChanged().collect { _state.update { it.copy(links = store.draft()) } }
        }
    }

    fun setInput(value: String) = _state.update { it.copy(input = value, message = null) }
    fun setCategory(c: StoryCategory) = _state.update { it.copy(category = c) }
    fun setSkipShort(v: Boolean) = _state.update { it.copy(skipShort = v) }
    fun setOnlyNew(v: Boolean) = _state.update { it.copy(onlyNew = v) }
    fun setSkipPurged(v: Boolean) = _state.update { it.copy(skipPurged = v) }

    /** Alle Zeilen sammeln: Übersichten werden durchgelesen, einzelne Geschichten-Links direkt übernommen. */
    fun collectAll() {
        val ui = _state.value
        if (ui.input.isBlank()) {
            _state.update { it.copy(message = "Bitte mindestens eine Adresse eintragen.") }
            return
        }
        collector.start(ui.input, LinkCollector.Options(onlyNew = ui.onlyNew, skipPurged = ui.skipPurged))
        _state.update { it.copy(message = null) }
    }

    fun cancelCollect() = collector.cancel()
    fun clearCollectResult() = collector.clearResult()

    fun clearLinks() = setLinks(emptyList())

    private fun setLinks(links: List<String>) {
        _state.update { it.copy(links = links) }
        AppScope.launch { store.saveDraft(links) }
    }

    /** Neue Liste starten (Hintergrundauftrag). */
    fun start() {
        val ui = _state.value
        if (ui.links.isEmpty()) {
            _state.update { it.copy(message = "Die Liste ist leer.") }
            return
        }
        AppScope.launch {
            if (job.value != null) return@launch
            store.prepare(ui.links, ui.category, if (ui.skipShort) LinkImportStore.DEFAULT_MIN_CHARS else 0)
            store.saveDraft(emptyList())
            _state.update { it.copy(links = emptyList(), message = null) }
            scheduler.enqueueLinkImport()
        }
    }

    /** Nach Abbruch, Anmeldung oder „zu viele Anfragen“ an der gespeicherten Stelle weitermachen. */
    fun resume() {
        AppScope.launch {
            store.update { it.copy(message = null) }
            scheduler.enqueueLinkImport()
        }
    }

    fun cancel() {
        AppScope.launch { scheduler.cancelLinkImport() }
    }

    /** Ergebnis verwerfen und eine neue Liste beginnen. */
    fun reset() {
        if (job.value != null) return
        store.clear()
    }

    /** Nur die fehlgeschlagenen Links, zum erneuten Einfügen. */
    fun failedLinksText(): String = progress.value.failed.joinToString("\n") { it.url }

    /** Fehlgeschlagene Links als neue Liste übernehmen (für „Noch einmal versuchen“). */
    fun retryFailed() {
        val failed = progress.value.failed.map { it.url }.distinct()
        if (failed.isEmpty() || job.value != null) return
        store.clear()
        setLinks(failed)
    }
}
