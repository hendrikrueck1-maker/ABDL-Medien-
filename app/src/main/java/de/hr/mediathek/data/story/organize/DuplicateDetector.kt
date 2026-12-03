package de.hr.mediathek.data.story.organize

/** Eine Geschichte für den Vergleich: Kennung, Text-Hash und der Text selbst wird erst beim Zeichnen gelesen. */
data class DupInput(val uuid: String, val textHash: String?)

/**
 * IDENTICAL = gleicher Text; SIMILAR = fast gleich (z. B. leicht geändert, anderer Titel);
 * CONTAINED = eine Sammelfassung enthält einzelne Kapitel, die auch einzeln vorhanden sind.
 */
enum class DupKind { IDENTICAL, SIMILAR, CONTAINED }

/**
 * Gruppe zusammengehöriger Geschichten; [similarity] ist die geschätzte Übereinstimmung (0..1).
 * Bei [DupKind.CONTAINED] ist [container] die Sammelfassung, die übrigen Mitglieder stecken darin.
 */
data class DupGroup(val kind: DupKind, val members: List<String>, val similarity: Float, val container: String? = null)

/**
 * Findet identische, sehr ähnliche und enthaltene Texte.
 *
 * Jeder Text wird in überlappende Fünf-Wort-Stücke zerlegt; davon wird ein fester Teil (jedes Stück, dessen Hash auf
 * 0 mod 8 endet) als Stichprobe behalten. Weil die Auswahl vom Inhalt abhängt, landen gleiche Stellen in allen Texten
 * in der Stichprobe – so lässt sich sowohl Ähnlichkeit (Jaccard) als auch Enthaltensein (Kapitel in Sammelfassung)
 * schätzen. Stücke, die in sehr vielen Geschichten vorkommen (Vorlagen, Hinweise, Signaturen), zählen nicht mit;
 * das verhindert falsche Treffer. Gruppen werden nicht über Ketten gebildet (A≈B, B≈C heißt nicht A≈C).
 */
object DuplicateDetector {
    private const val SHINGLE = 5
    private const val SAMPLE_MASK = 7L
    private const val MIN_WORDS_SIMILAR = 40
    /** Mindestens so viele gemeinsame Stichproben, damit ein Paar überhaupt zählt. */
    private const val MIN_SHARED = 4
    /** Stichproben in mehr als so vielen Geschichten gelten als Vorlage und zählen nicht. */
    private const val COMMON_MIN = 12

    /** Stichprobe eines Textes (sortiert, ohne Doppelte); null bei zu kurzen Texten (dort zählt nur der exakte Hash). */
    class Signature(val values: LongArray, val words: Int)

    internal fun tokens(text: String): List<String> {
        val out = ArrayList<String>(text.length / 6)
        val sb = StringBuilder()
        for (ch in text) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
            } else if (sb.isNotEmpty()) {
                out += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    fun signature(text: String): Signature? {
        val words = tokens(text)
        if (words.size < MIN_WORDS_SIMILAR) return null
        val hashes = words.map { mix(it.hashCode().toLong() * -0x61c8864680b583ebL) }
        val out = HashSet<Long>()
        for (i in 0..words.size - SHINGLE) {
            var h = 1125899906842597L
            for (k in 0 until SHINGLE) h = h * 31 + hashes[i + k]
            h = mix(h)
            if (h and SAMPLE_MASK == 0L) out += h
        }
        // Zu wenige Stichproben (sehr kurzer Text): nur der exakte Hash zählt.
        if (out.size < MIN_SHARED) return null
        return Signature(out.toLongArray().also { it.sort() }, words.size)
    }

    private fun mix(x: Long): Long {
        var z = x
        z = (z xor (z ushr 33)) * -0xae502812aa7333L
        z = (z xor (z ushr 33)) * -0x3b314601e57a13adL
        return z xor (z ushr 33)
    }

    /** Ähnlichkeit zweier Stichproben (Jaccard), für Tests und Anzeige. */
    fun similarity(a: Signature, b: Signature): Float {
        val inter = intersect(a.values, b.values)
        val union = a.values.size + b.values.size - inter
        return if (union == 0) 0f else inter.toFloat() / union
    }

    private fun intersect(a: LongArray, b: LongArray): Int {
        var i = 0; var j = 0; var n = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> { n++; i++; j++ }
                a[i] < b[j] -> i++
                else -> j++
            }
        }
        return n
    }

    /**
     * Gruppiert. [inputs] mit gleichem Hash sind identisch; Signaturen in [signatures] (nach Kennung) liefern die
     * ähnlichen ([minSimilarity], Jaccard) und die enthaltenen ([minContained] des kürzeren Textes steckt im längeren,
     * der mindestens [minSizeRatio]-mal so lang ist).
     */
    fun group(
        inputs: List<DupInput>,
        signatures: Map<String, Signature>,
        minSimilarity: Float = 0.5f,
        minContained: Float = 0.8f,
        minSizeRatio: Float = 1.4f,
    ): List<DupGroup> {
        val out = ArrayList<DupGroup>()

        // 1) Identisch (gleicher Hash) – hier ist Gruppieren über alle gleichen Hashes richtig.
        val identicalWith = HashMap<String, String>() // uuid -> Hash der identischen Gruppe
        inputs.filter { !it.textHash.isNullOrEmpty() }.groupBy { it.textHash!! }.values.filter { it.size >= 2 }.forEach { same ->
            out += DupGroup(DupKind.IDENTICAL, same.map { it.uuid }, 1f)
            same.forEach { identicalWith[it.uuid] = it.textHash!! }
        }

        // 2) Paare über gemeinsame Stichproben zählen.
        val ids = signatures.keys.toList()
        val sigs = ids.map { signatures.getValue(it) }
        val total = sigs.sumOf { it.values.size }
        val packed = LongArray(total)
        var p = 0
        sigs.forEachIndexed { idx, s -> for (v in s.values) packed[p++] = (v and HIGH_MASK) or idx.toLong() }
        packed.sort()
        val commonLimit = maxOf(COMMON_MIN, ids.size / 100)
        val shared = HashMap<Long, Int>()
        var start = 0
        while (start < packed.size) {
            val key = packed[start] and HIGH_MASK
            var end = start + 1
            while (end < packed.size && (packed[end] and HIGH_MASK) == key) end++
            val run = end - start
            if (run in 2..commonLimit) {
                for (a in start until end) for (b in a + 1 until end) {
                    val ia = (packed[a] and LOW_MASK).toInt()
                    val ib = (packed[b] and LOW_MASK).toInt()
                    if (ia == ib) continue
                    val pair = if (ia < ib) (ia.toLong() shl 32) or ib.toLong() else (ib.toLong() shl 32) or ia.toLong()
                    shared[pair] = (shared[pair] ?: 0) + 1
                }
            }
            start = end
        }

        // 3) Paare bewerten.
        data class Edge(val a: Int, val b: Int, val score: Float)
        val similar = ArrayList<Edge>()
        val containedIn = HashMap<Int, MutableList<Pair<Int, Float>>>() // Sammelfassung -> (Kapitel, Anteil)
        for ((pair, inter) in shared) {
            if (inter < MIN_SHARED) continue
            val a = (pair ushr 32).toInt()
            val b = (pair and 0xFFFFFFFFL).toInt()
            val ua = ids[a]; val ub = ids[b]
            val ha = identicalWith[ua]
            if (ha != null && ha == identicalWith[ub]) continue
            val sa = sigs[a].values.size; val sb = sigs[b].values.size
            val jaccard = inter.toFloat() / (sa + sb - inter)
            if (jaccard >= minSimilarity) {
                similar += Edge(a, b, jaccard)
                continue
            }
            val small = if (sa <= sb) a else b
            val big = if (small == a) b else a
            val contained = inter.toFloat() / minOf(sa, sb)
            if (contained >= minContained && maxOf(sa, sb) >= minSizeRatio * minOf(sa, sb)) {
                containedIn.getOrPut(big) { ArrayList() } += small to contained
            }
        }

        // Ähnliche: Gruppe nur, wenn jedes Mitglied jedem anderen ähnlich ist (keine Ketten).
        val edgeSet = similar.associateBy { (minOf(it.a, it.b).toLong() shl 32) or maxOf(it.a, it.b).toLong() }
        fun edge(x: Int, y: Int) = edgeSet[(minOf(x, y).toLong() shl 32) or maxOf(x, y).toLong()]
        val groups = ArrayList<MutableList<Int>>()
        val groupOf = HashMap<Int, MutableList<Int>>()
        for (e in similar.sortedByDescending { it.score }) {
            val ga = groupOf[e.a]; val gb = groupOf[e.b]
            when {
                ga == null && gb == null -> mutableListOf(e.a, e.b).also { groups += it; groupOf[e.a] = it; groupOf[e.b] = it }
                ga != null && gb == null && ga.all { m -> m == e.a || edge(m, e.b) != null } -> { ga += e.b; groupOf[e.b] = ga }
                gb != null && ga == null && gb.all { m -> m == e.b || edge(m, e.a) != null } -> { gb += e.a; groupOf[e.a] = gb }
                ga != null && ga === gb -> Unit
                else -> groups += mutableListOf(e.a, e.b) // eigenes Paar statt Kette
            }
        }
        for (g in groups) {
            val scores = ArrayList<Float>()
            for (i in g.indices) for (j in i + 1 until g.size) edge(g[i], g[j])?.let { scores += it.score }
            out += DupGroup(DupKind.SIMILAR, g.map { ids[it] }, scores.minOrNull() ?: minSimilarity)
        }

        // Enthalten: Sammelfassung samt der Kapitel, die in ihr stecken.
        for ((big, parts) in containedIn) {
            val members = listOf(ids[big]) + parts.sortedBy { it.first }.map { ids[it.first] }
            out += DupGroup(DupKind.CONTAINED, members, parts.minOf { it.second }, container = ids[big])
        }
        return out.sortedWith(compareBy({ it.kind }, { -it.members.size }, { -it.similarity }))
    }

    /** Obere 40 Bit: Stichprobe; untere 24 Bit: Nummer der Geschichte (bis 16 Mio.). */
    private const val LOW_MASK = 0xFFFFFFL
    private const val HIGH_MASK = LOW_MASK.inv()
}
