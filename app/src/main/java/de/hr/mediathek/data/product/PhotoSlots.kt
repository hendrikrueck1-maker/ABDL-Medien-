package de.hr.mediathek.data.product

import de.hr.mediathek.data.db.PhotoKind
import de.hr.mediathek.data.db.ProductPhotoEntity

/** Regeln, wohin ein neues Foto (z. B. aus der In-App-Kamera) einsortiert wird. */
object PhotoSlots {

    /**
     * Zeile für ein neues Foto der Art [kind]:
     * Verpackung/Produktfoto immer 0; Trocken/Nass füllen die erste Zeile, in der diese Seite
     * des Paares fehlt, sonst beginnt eine neue Zeile.
     */
    fun rowFor(kind: PhotoKind, photos: List<ProductPhotoEntity>): Int {
        if (kind == PhotoKind.PACKAGE || kind == PhotoKind.DETAIL) return 0
        val worn = photos.filter { it.deletedAt == null && (it.kind == PhotoKind.WORN_DRY || it.kind == PhotoKind.WORN_WET) }
        val rows = worn.map { it.rowIndex }.distinct().sorted()
        val gap = rows.firstOrNull { r -> worn.none { it.rowIndex == r && it.kind == kind } }
        return gap ?: ((rows.maxOrNull() ?: -1) + 1)
    }

    /** Start für „📷 Paar“: offenes Paar zuerst mit Nass vervollständigen, sonst mit Trocken neu beginnen. */
    fun preferredWornKind(photos: List<ProductPhotoEntity>): PhotoKind {
        val wetRow = rowFor(PhotoKind.WORN_WET, photos)
        val hasDry = photos.any { it.deletedAt == null && it.kind == PhotoKind.WORN_DRY && it.rowIndex == wetRow }
        return if (hasDry) PhotoKind.WORN_WET else PhotoKind.WORN_DRY
    }

    /** Art, mit der die Kamera nach dem Speichern weitermacht (Paare: trocken → nass → trocken …). */
    fun next(kind: PhotoKind): PhotoKind = when (kind) {
        PhotoKind.PACKAGE -> PhotoKind.DETAIL
        PhotoKind.DETAIL -> PhotoKind.DETAIL
        PhotoKind.WORN_DRY -> PhotoKind.WORN_WET
        PhotoKind.WORN_WET -> PhotoKind.WORN_DRY
    }

    fun label(kind: PhotoKind): String = when (kind) {
        PhotoKind.PACKAGE -> "Verpackung"
        PhotoKind.DETAIL -> "Produktfoto"
        PhotoKind.WORN_DRY -> "Trocken"
        PhotoKind.WORN_WET -> "Nass"
    }

    /** Beschriftung inklusive Paar-Nummer, z. B. „Nass · Paar 2“. */
    fun targetLabel(kind: PhotoKind, photos: List<ProductPhotoEntity>): String =
        if (kind == PhotoKind.WORN_DRY || kind == PhotoKind.WORN_WET) "${label(kind)} · Paar ${rowFor(kind, photos) + 1}" else label(kind)
}
