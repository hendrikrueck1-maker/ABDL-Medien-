package de.hr.mediathek.data.product

import de.hr.mediathek.data.db.PhotoKind
import de.hr.mediathek.data.db.ProductPhotoEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoSlotsTest {
    private fun p(kind: PhotoKind, row: Int, deleted: Boolean = false) =
        ProductPhotoEntity(productUuid = "x", kind = kind, rowIndex = row, filePath = "f", deletedAt = if (deleted) 1L else null)

    @Test fun leer_beginntBeiZeileNull() {
        assertEquals(0, PhotoSlots.rowFor(PhotoKind.WORN_DRY, emptyList()))
        assertEquals(0, PhotoSlots.rowFor(PhotoKind.WORN_WET, emptyList()))
        assertEquals(0, PhotoSlots.rowFor(PhotoKind.PACKAGE, listOf(p(PhotoKind.PACKAGE, 0))))
    }

    @Test fun nassFuelltOffenesPaar_trockenBeginntNeueZeile() {
        val photos = listOf(p(PhotoKind.WORN_DRY, 0))
        assertEquals(0, PhotoSlots.rowFor(PhotoKind.WORN_WET, photos))
        assertEquals(1, PhotoSlots.rowFor(PhotoKind.WORN_DRY, photos))
    }

    @Test fun lueckeInDerMitteWirdGefuellt() {
        val photos = listOf(
            p(PhotoKind.WORN_DRY, 0), p(PhotoKind.WORN_WET, 0),
            p(PhotoKind.WORN_WET, 1),
            p(PhotoKind.WORN_DRY, 2), p(PhotoKind.WORN_WET, 2),
        )
        assertEquals(1, PhotoSlots.rowFor(PhotoKind.WORN_DRY, photos))
        assertEquals(3, PhotoSlots.rowFor(PhotoKind.WORN_WET, photos))
    }

    @Test fun geloeschteFotosZaehlenNicht() {
        val photos = listOf(p(PhotoKind.WORN_DRY, 0), p(PhotoKind.WORN_WET, 0, deleted = true))
        assertEquals(0, PhotoSlots.rowFor(PhotoKind.WORN_WET, photos))
    }

    @Test fun serienablauf() {
        assertEquals(PhotoKind.DETAIL, PhotoSlots.next(PhotoKind.PACKAGE))
        assertEquals(PhotoKind.WORN_WET, PhotoSlots.next(PhotoKind.WORN_DRY))
        assertEquals(PhotoKind.WORN_DRY, PhotoSlots.next(PhotoKind.WORN_WET))
        assertEquals("Nass · Paar 1", PhotoSlots.targetLabel(PhotoKind.WORN_WET, listOf(p(PhotoKind.WORN_DRY, 0))))
    }

    @Test fun paarStart() {
        assertEquals(PhotoKind.WORN_DRY, PhotoSlots.preferredWornKind(emptyList()))
        assertEquals(PhotoKind.WORN_WET, PhotoSlots.preferredWornKind(listOf(p(PhotoKind.WORN_DRY, 0))))
        assertEquals(PhotoKind.WORN_DRY, PhotoSlots.preferredWornKind(listOf(p(PhotoKind.WORN_DRY, 0), p(PhotoKind.WORN_WET, 0))))
    }
}
