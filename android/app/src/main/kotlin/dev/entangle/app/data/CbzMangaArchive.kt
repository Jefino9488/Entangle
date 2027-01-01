package dev.entangle.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

internal object CbzMangaArchive {
    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val pageCache =
        object : LruCache<String, Bitmap>(ReaderMemoryBudget.mangaPageCacheBytes()) {
            override fun sizeOf(
                key: String,
                value: Bitmap,
            ): Int = value.allocationByteCount
        }

    fun listEntries(path: String): List<String> {
        val file = File(path)
        if (!file.isFile) return emptyList()
        return runCatching {
            ZipFile(file).use { zip ->
                zip
                    .entries()
                    .asSequence()
                    .filter { !it.isDirectory }
                    .map { it.name }
                    .filter { name ->
                        val base = name.substringAfterLast('/')
                        !base.startsWith(".") &&
                            !name.contains("__MACOSX", ignoreCase = true) &&
                            name.substringAfterLast('.', "").lowercase() in imageExts
                    }.sortedWith(NaturalPathComparator)
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    suspend fun pageCount(path: String): Int =
        withContext(Dispatchers.IO) {
            listEntries(path).size
        }

    suspend fun loadPageBitmap(
        path: String,
        entryName: String,
        maxWidth: Int = 1400,
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheKey = "$path::$entryName::$maxWidth"
            pageCache.get(cacheKey)?.let { return@withContext it }
            val file = File(path)
            if (!file.isFile) return@withContext null
            runCatching {
                ZipFile(file).use { zip ->
                    val entry = zip.getEntry(entryName) ?: return@use null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use null
                    var sample = 1
                    while (bounds.outWidth / sample > maxWidth * 2) {
                        sample *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    zip
                        .getInputStream(entry)
                        .use {
                            BitmapFactory.decodeStream(it, null, decodeOpts)
                        }?.also { bmp ->
                            pageCache.put(cacheKey, bmp)
                        }
                }
            }.getOrNull()
        }

    suspend fun loadCoverBitmap(path: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val first = listEntries(path).firstOrNull() ?: return@withContext null
            loadPageBitmap(path, first, maxWidth = 360)
        }
}

private object NaturalPathComparator : Comparator<String> {
    private val chunkRegex = Regex("(\\d+|\\D+)")

    override fun compare(
        a: String,
        b: String,
    ): Int {
        val partsA = chunkRegex.findAll(a.lowercase()).map { it.value }.toList()
        val partsB = chunkRegex.findAll(b.lowercase()).map { it.value }.toList()
        val limit = minOf(partsA.size, partsB.size)
        for (i in 0 until limit) {
            val sa = partsA[i]
            val sb = partsB[i]
            val na = sa.toLongOrNull()
            val nb = sb.toLongOrNull()
            val cmp =
                if (na != null && nb != null) {
                    na.compareTo(nb)
                } else {
                    sa.compareTo(sb)
                }
            if (cmp != 0) return cmp
        }
        return partsA.size.compareTo(partsB.size)
    }
}
