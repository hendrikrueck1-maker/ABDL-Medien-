package de.hr.mediathek.feature.stories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.hr.mediathek.data.db.SettingDao
import de.hr.mediathek.data.db.SettingEntity
import de.hr.mediathek.data.db.StoryCategory
import de.hr.mediathek.data.db.StoryFolderEntity
import de.hr.mediathek.data.db.StoryRow
import de.hr.mediathek.data.story.StoryRepository
import de.hr.mediathek.data.story.organize.StoryOrganizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class StoriesViewModel @Inject constructor(
    private val repository: StoryRepository,
    private val organizer: StoryOrganizer,
    private val settings: SettingDao,
    private val storage: de.hr.mediathek.data.storage.StorageRepository,
) : ViewModel() {
    /** Kein Arbeitsordner gewählt: Geschichten werden nicht automatisch gesichert (z. B. auf dem Handy). */
    private val _backupMissing = MutableStateFlow(false)
    val backupMissing: StateFlow<Boolean> = _backupMissing

    init {
        viewModelScope.launch { _backupMissing.value = storage.getWorkFolderUri() == null }
    }

    private val _filter = MutableStateFlow(StoryFilter())
    val filter: StateFlow<StoryFilter> = _filter

    private val expanded = MutableStateFlow(StoryCategory.entries.map { "cat:${it.name}" }.toSet())

    private val data: StateFlow<StoryData> = combine(
        repository.observeActive(),
        repository.observeSeriesRows(),
        repository.observeFolders(),
        repository.observeFolderItems(),
    ) { active, series, folders, items -> StoryData(active, series, folders, items, loaded = true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StoryData(loaded = false))

    /** Alle Seiten (Quellen) mit Anzahl, für den Filter „Seite“. */
    val sites: StateFlow<List<Pair<String, Int>>> = data.map { d -> StoryListBuilder.sites(d.active) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folders: StateFlow<List<StoryFolderEntity>> = repository.observeFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folderItems = repository.observeFolderItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val deleted: StateFlow<List<StoryRow>> = repository.observeDeleted()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** null = Daten noch nicht geladen (dann keine Seite 1 vortäuschen). */
    val items: StateFlow<List<ListItem>?> = combine(data, _filter, expanded) { d, f, open ->
        if (!d.loaded) null else if (f.trash) emptyList() else StoryListBuilder.build(d, f, open)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val trash: StateFlow<List<StoryRow>> = deleted

    private val page = MutableStateFlow(0)
    private val ready = MutableStateFlow(false)

    /** Die aktuelle Seite mit 10 Einträgen. */
    val paged: StateFlow<PagedUi> = combine(items, page, ready) { list, p, ok ->
        if (!ok || list == null) PagedUi() else StoryPaging.build(list, p)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PagedUi())

    /** Zuletzt geöffnete Geschichte (wird vom Leser gesetzt). */
    val lastOpened: StateFlow<String?> = settings.observe(K_LAST_OPEN)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val continueReading: StateFlow<List<StoryRow>> = data.combine(_filter) { d, f ->
        if (f.trash || f.query.isNotBlank()) emptyList() else StoryListBuilder.continueReading(d.active)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            // Ansicht, Sortierung, Ordner und Seite vom letzten Mal wiederherstellen.
            val view = settings.get(K_VIEW)?.let { runCatching { StoryView.valueOf(it) }.getOrNull() } ?: StoryView.LIST
            val sort = settings.get(K_SORT)?.let { runCatching { StorySort.valueOf(it) }.getOrNull() } ?: StorySort.NEWEST
            val read = settings.get(K_READ)?.let { runCatching { ReadState.valueOf(it) }.getOrNull() } ?: ReadState.ALL
            val folder = settings.get(K_FOLDER)?.takeIf { it.isNotEmpty() }
            val kind = settings.get(K_KIND)?.let { runCatching { StoryKind.valueOf(it) }.getOrNull() } ?: StoryKind.ALL
            val placement = settings.get(K_PLACEMENT)?.let { runCatching { SeriesPlacement.valueOf(it) }.getOrNull() } ?: SeriesPlacement.MIXED
            val site = settings.get(K_SITE)?.takeIf { it != NO_SITE }
            val query = settings.get(K_QUERY).orEmpty()
            _filter.value = StoryFilter(view = view, sort = sort, readState = read, folder = folder, kind = kind, placement = placement, site = site, query = query)
            page.value = settings.get(K_PAGE)?.toIntOrNull() ?: 0
            pageBeforeSearch = settings.get(K_PAGE_BEFORE)?.toIntOrNull()
            ready.value = true
        }
        viewModelScope.launch {
            repository.purgeExpired()
            repository.backfillWordCounts()
        }
    }

    /** Seite vor Beginn einer Suche; nach dem Löschen der Suche geht es dorthin zurück. */
    private var pageBeforeSearch: Int? = null

    /**
     * Änderungen an Filter, Ansicht oder Ordner beginnen auf Seite 1. Bei der Suche wird die Seite von vorher gemerkt
     * und nach dem Löschen des Suchtextes wiederhergestellt.
     */
    fun update(block: (StoryFilter) -> StoryFilter) {
        val old = _filter.value
        val new = block(old)
        if (new == old) return
        val wasSearching = old.query.isNotBlank()
        val isSearching = new.query.isNotBlank()
        val onlyQueryChanged = new.copy(query = old.query) == old
        val target = when {
            !wasSearching && isSearching -> { if (pageBeforeSearch == null) pageBeforeSearch = page.value; 0 }
            wasSearching && !isSearching && onlyQueryChanged -> (pageBeforeSearch ?: 0).also { pageBeforeSearch = null }
            else -> { if (!isSearching) pageBeforeSearch = null; 0 }
        }
        _filter.value = new
        page.value = target
        viewModelScope.launch {
            settings.set(SettingEntity(K_VIEW, new.view.name))
            settings.set(SettingEntity(K_SORT, new.sort.name))
            settings.set(SettingEntity(K_READ, new.readState.name))
            settings.set(SettingEntity(K_FOLDER, new.folder.orEmpty()))
            settings.set(SettingEntity(K_KIND, new.kind.name))
            settings.set(SettingEntity(K_PLACEMENT, new.placement.name))
            settings.set(SettingEntity(K_SITE, new.site ?: NO_SITE))
            settings.set(SettingEntity(K_QUERY, new.query))
            settings.set(SettingEntity(K_PAGE, target.toString()))
            settings.set(SettingEntity(K_PAGE_BEFORE, pageBeforeSearch?.toString().orEmpty()))
        }
    }

    /** Geschichte, die beim Zurückkommen sichtbar sein soll (zuletzt geöffnet oder gerade zusammengeführt). */
    private var reveal: String? = null

    /** Merkt sich die geöffnete Geschichte, damit die Liste beim Zurückkommen auf ihrer Seite steht. */
    fun opened(uuid: String) { reveal = uuid }

    /**
     * Nach dem Zurückkommen: Seite mit der gemerkten Geschichte zeigen (auch wenn sie sich durch Sortierung, Lesestand
     * oder Zusammenführen verschoben hat). Gibt den Schlüssel des Eintrags zurück, zu dem gescrollt werden soll.
     */
    fun revealPending(): String? {
        val id = reveal ?: return null
        val list = items.value ?: return null
        reveal = null
        val pages = StoryPaging.paginate(list)
        val p = pages.indexOfFirst { pg -> pg.any { it.contains(id) } }
        if (p < 0) return null
        if (p != page.value) {
            page.value = p
            viewModelScope.launch { settings.set(SettingEntity(K_PAGE, p.toString())) }
        }
        return pages[p].firstOrNull { it.contains(id) }?.key
    }

    private fun ListItem.contains(id: String): Boolean = when (this) {
        is ListItem.Single -> row.uuid == id
        is ListItem.SeriesGroup -> parts.any { it.uuid == id }
        else -> false
    }

    fun setPage(value: Int) {
        val last = paged.value.pageCount - 1
        val p = value.coerceIn(0, maxOf(last, 0))
        page.value = p
        viewModelScope.launch { settings.set(SettingEntity(K_PAGE, p.toString())) }
    }

    fun toggleExpanded(key: String) = expanded.update { if (key in it) it - key else it + key }

    suspend fun createEmpty(): String = repository.create("", "")

    // Gezielte Einzel-Updates (nie die ganze Geschichte zurückschreiben, siehe Leser).
    fun toggleFavorite(row: StoryRow) = viewModelScope.launch { repository.setFavorite(row.uuid, !row.favorite) }
    fun toggleContinue(row: StoryRow) = viewModelScope.launch { repository.setContinue(row.uuid, !row.continueFlag) }
    fun togglePartsMissing(row: StoryRow) = viewModelScope.launch { repository.setPartsMissing(row.uuid, !row.partsMissing) }
    fun setCategory(row: StoryRow, category: StoryCategory) = viewModelScope.launch { repository.setCategory(row.uuid, category) }
    fun setRating(row: StoryRow, rating: Int) = viewModelScope.launch { repository.setRating(row.uuid, if (row.rating == rating) 0 else rating) }

    // --- Zusammenführen (Mehrfachauswahl) ---
    private val _selection = MutableStateFlow<List<String>?>(null)
    /** null = keine Auswahl aktiv; sonst die gewählten Geschichten in der Reihenfolge des Antippens. */
    val selection: StateFlow<List<String>?> = _selection

    /** Auswahl beginnen, optional gleich mit der lang gedrückten Geschichte (bzw. allen Teilen einer Serie). */
    fun startSelection(initial: List<String> = emptyList()) { _selection.value = initial.distinct() }
    fun cancelSelection() { _selection.value = null }
    fun toggleSelected(uuids: List<String>) = _selection.update { sel ->
        sel?.let { if (uuids.all { it in sel }) sel - uuids.toSet() else sel + uuids.filter { it !in sel } }
    }

    /** Gewählte Geschichten (auch ganze Serien) als Serie zusammenführen; gibt die UUID der Serie zurück. */
    suspend fun mergeSelected(name: String): String? {
        val ids = _selection.value.orEmpty()
        if (ids.size < 2) return null
        val series = organizer.mergeIntoSeries(name, ids)
        _selection.value = null
        reveal = ids.first()
        return series
    }

    fun delete(row: StoryRow) = viewModelScope.launch { repository.delete(row.uuid) }

    /** Alle Geschichten, die die Liste mit Suche und Filter gerade zeigt (über alle Seiten, Serien mit allen Teilen). */
    fun visibleStoryUuids(): List<String> = items.value.orEmpty().flatMap { i ->
        when (i) {
            is ListItem.Single -> listOf(i.row.uuid)
            is ListItem.SeriesGroup -> i.parts.map { it.uuid }
            else -> emptyList()
        }
    }.distinct()

    private val _lastBulk = MutableStateFlow<List<String>>(emptyList())
    /** Zuletzt gesammelt gelöschte Geschichten, damit „Rückgängig“ möglich ist. */
    val lastBulk: StateFlow<List<String>> = _lastBulk

    /** Die angezeigten Geschichten in den Papierkorb (läuft auch weiter, wenn die Seite verlassen wird). */
    fun deleteVisible(uuids: List<String>) {
        _lastBulk.value = uuids
        de.hr.mediathek.core.AppScope.launch { repository.deleteMany(uuids) }
    }

    fun undoBulkDelete() {
        val ids = _lastBulk.value
        _lastBulk.value = emptyList()
        de.hr.mediathek.core.AppScope.launch { repository.restoreMany(ids) }
    }

    fun dismissBulk() { _lastBulk.value = emptyList() }

    fun restoreAll() {
        val ids = trash.value.map { it.uuid }
        de.hr.mediathek.core.AppScope.launch { repository.restoreMany(ids) }
    }

    fun emptyTrash() {
        val ids = trash.value.map { it.uuid }
        de.hr.mediathek.core.AppScope.launch { repository.purgeMany(ids) }
    }
    fun restore(row: StoryRow) = viewModelScope.launch { repository.restore(row.uuid) }
    fun purge(row: StoryRow) = viewModelScope.launch { repository.purge(row.uuid) }

    // --- Ordner ---
    fun createFolder(name: String, parent: String?) = viewModelScope.launch { organizer.createFolder(name, parent) }
    fun renameFolder(uuid: String, name: String) = viewModelScope.launch { organizer.renameFolder(uuid, name) }
    fun deleteFolder(folder: StoryFolderEntity) = viewModelScope.launch {
        organizer.deleteFolder(folder)
        update { if (it.folder == folder.uuid) it.copy(folder = folder.parentUuid) else it }
    }
    fun setInFolder(folderUuid: String, storyUuids: List<String>, inFolder: Boolean) =
        viewModelScope.launch { organizer.setManyInFolder(folderUuid, storyUuids, inFolder) }
    fun createFolderAndAdd(name: String, storyUuids: List<String>) = viewModelScope.launch {
        val id = organizer.createFolder(name, null)
        organizer.setManyInFolder(id, storyUuids, true)
    }

    private companion object {
        const val K_VIEW = "stories_view"
        const val K_SORT = "stories_sort"
        const val K_READ = "stories_read_state"
        const val K_FOLDER = "stories_folder"
        const val K_PAGE = "stories_page"
        const val K_LAST_OPEN = "stories_last_open"
        const val K_KIND = "stories_kind"
        const val K_PLACEMENT = "stories_placement"
        const val K_SITE = "stories_site"
        const val K_QUERY = "stories_query"
        const val K_PAGE_BEFORE = "stories_page_before_search"
        const val NO_SITE = "__all__"
    }
}
