package de.hr.mediathek.data.product

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import de.hr.mediathek.data.storage.StorageRepository
import de.hr.mediathek.data.trash.SafOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Produktfotos liegen unverändert im Arbeitsordner unter produktfotos/<Produkt-UUID>/. */
@Singleton
class ProductPhotoStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: StorageRepository,
) {
    /** Speichert Bytes und gibt den relativen Pfad zurück; null, wenn kein Arbeitsordner erreichbar ist. */
    suspend fun save(productUuid: String, name: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        try {
            val tree = storage.getWorkFolderUri() ?: return@withContext null
            val resolver = context.contentResolver
            val root = DocumentsContract.getTreeDocumentId(tree)
            val photos = SafOps.findOrCreateDir(resolver, tree, root, DIR, true) ?: return@withContext null
            val dir = SafOps.findOrCreateDir(resolver, tree, photos, productUuid, true) ?: return@withContext null
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dir)
            val created = DocumentsContract.createDocument(resolver, parent, "image/jpeg", name) ?: return@withContext null
            resolver.openOutputStream(created, "w")?.use { it.write(bytes) } ?: return@withContext null
            "$DIR/$productUuid/$name"
        } catch (e: Exception) {
            null
        }
    }

    suspend fun saveFrom(productUuid: String, name: String, source: Uri): String? = withContext(Dispatchers.IO) {
        val bytes = try {
            context.contentResolver.openInputStream(source)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } ?: return@withContext null
        save(productUuid, name, bytes)
    }

    suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        runCatching {
            val tree = storage.getWorkFolderUri() ?: return@runCatching
            val docId = findDocId(tree, path) ?: return@runCatching
            SafOps.delete(context.contentResolver, tree, docId)
        }
    }

    /** Lädt ein verkleinertes, richtig gedrehtes Bild; null, wenn die Datei fehlt (Karte nicht eingelegt) oder defekt ist. */
    suspend fun load(path: String, maxPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val tree = storage.getWorkFolderUri() ?: return@withContext null
            val docId = findDocId(tree, path) ?: return@withContext null
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
            val resolver = context.contentResolver
            decodeOriented(maxPx) { resolver.openInputStream(uri) }
        } catch (e: Exception) {
            null
        }
    }

    /** Übernimmt eine Kameraaufnahme unverändert (inkl. EXIF) in den Arbeitsordner. */
    suspend fun saveFile(productUuid: String, name: String, file: File): String? = withContext(Dispatchers.IO) {
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            null
        } ?: return@withContext null
        save(productUuid, name, bytes)
    }

    private fun findDocId(tree: Uri, path: String): String? {
        val resolver = context.contentResolver
        val dirPath = path.substringBeforeLast('/')
        val name = path.substringAfterLast('/')
        val dir = SafOps.resolveDir(resolver, tree, dirPath) ?: return null
        return SafOps.children(resolver, tree, dir).firstOrNull { !it.isDir && it.name == name }?.docId
    }

    companion object {
        const val DIR = "produktfotos"

        /**
         * Dekodiert verkleinert (Zweierpotenz-Sampling) und dreht nach der EXIF-Ausrichtung,
         * damit Kamerafotos (die nur ein EXIF-Drehflag tragen) aufrecht erscheinen.
         * [open] wird mehrfach aufgerufen und muss jedes Mal einen frischen Stream liefern.
         */
        fun decodeOriented(maxPx: Int, open: () -> InputStream?): Bitmap? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                null
            } else {
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
                val raw = open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                val orientation = try {
                    open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                } catch (e: Exception) {
                    null
                } ?: ExifInterface.ORIENTATION_NORMAL
                raw?.let { applyOrientation(it, orientation) }
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }

        private fun applyOrientation(bmp: Bitmap, orientation: Int): Bitmap {
            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
                else -> return bmp
            }
            val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (out !== bmp) bmp.recycle()
            return out
        }

        fun jpeg(bitmap: Bitmap, quality: Int = 90): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return out.toByteArray()
        }
    }
}
