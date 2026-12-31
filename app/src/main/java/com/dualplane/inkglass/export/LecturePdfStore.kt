package com.dualplane.inkglass.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Zero-RAM disk-backed Lecture PDF session store (v14.11.0).
 *
 * Each snapped page (Screen + Ink or Ink-only) is downscaled to <=1920px JPEG (~150 KB)
 * and written straight to app-private storage (`filesDir/lecture_pdf_pages/`), then its
 * Bitmap is recycled immediately so 0 MB is retained in RAM across a 60-slide lecture.
 *
 * On export, pages are streamed 1 JPEG at a time into Android's native PdfDocument
 * (~12 MB peak RAM, zero third-party PDF library bloat) and survive app restarts.
 */
object LecturePdfStore {
    private const val DIR_NAME = "lecture_pdf_pages"
    private const val MAX_DIM = 1920
    private const val JPEG_QUALITY = 85

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "inkglass-lecture-pdf").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun pagesDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    fun listPageFiles(context: Context): List<File> =
        pagesDir(context)
            .listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: emptyList()

    fun pageCount(context: Context): Int = listPageFiles(context).size

    fun clearPages(context: Context): Int {
        val files = listPageFiles(context)
        var removed = 0
        for (f in files) {
            if (f.delete()) removed++
        }
        return removed
    }

    /**
     * Synchronously appends a Bitmap as a compressed JPEG page and returns the new total page count.
     * Does NOT recycle the caller's input bitmap; any scaled copy is recycled immediately.
     */
    fun appendBitmapSync(context: Context, bitmap: Bitmap): Int {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val scaled = if (w > MAX_DIM || h > MAX_DIM) {
            val ratio = MAX_DIM.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * ratio).toInt().coerceAtLeast(1)
            val nh = (h * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        try {
            val outFile = File(pagesDir(context), "page_${timestamp()}.jpg")
            FileOutputStream(outFile).use { fos ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)) {
                    error("JPEG compression failed")
                }
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        return pageCount(context)
    }

    /**
     * Appends an already-saved image URI (e.g. from MediaStore) into the disk-backed Lecture PDF session
     * with O(1) memory usage.
     */
    fun appendUriPageAsync(
        context: Context,
        imageUri: Uri,
        onComplete: (ok: Boolean, totalPages: Int, error: String?) -> Unit
    ) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val res = runCatching {
                val cr = appCtx.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                cr.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    error("Could not read saved image")
                }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= MAX_DIM && bounds.outHeight / (sample * 2) >= MAX_DIM) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = cr.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: error("Could not decode saved image")
                try {
                    appendBitmapSync(appCtx, bmp)
                } finally {
                    bmp.recycle()
                }
            }
            mainHandler.post {
                res.fold(
                    onSuccess = { count -> onComplete(true, count, null) },
                    onFailure = { err -> onComplete(false, pageCount(appCtx), err.message ?: "Append failed") }
                )
            }
        }
    }

    /**
     * Streams all stored JPEG pages one-by-one into a PDF file (outputStream) with ~1-frame peak RAM.
     */
    fun writeLecturePdfToFile(context: Context, destFile: File): Int {
        val files = listPageFiles(context)
        if (files.isEmpty()) error("No lecture pages saved yet")
        val doc = PdfDocument()
        try {
            var written = 0
            for (f in files) {
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
                try {
                    val pageInfo = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, written + 1).create()
                    val page = doc.startPage(pageInfo)
                    page.canvas.drawBitmap(bmp, 0f, 0f, null)
                    doc.finishPage(page)
                    written++
                } finally {
                    bmp.recycle()
                }
            }
            if (written == 0) error("No readable lecture pages found")
            FileOutputStream(destFile).use { out -> doc.writeTo(out) }
            return written
        } finally {
            doc.close()
        }
    }

    fun exportLecturePdfAsync(
        context: Context,
        clearAfterExport: Boolean = false,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val result = runCatching {
                val files = listPageFiles(appCtx)
                if (files.isEmpty()) error("No lecture pages snapped yet — tap Save then + PDF")
                val doc = PdfDocument()
                var lastW = 0
                var lastH = 0
                var written = 0
                try {
                    for (f in files) {
                        val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
                        try {
                            lastW = bmp.width
                            lastH = bmp.height
                            val pageInfo = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, written + 1).create()
                            val page = doc.startPage(pageInfo)
                            page.canvas.drawBitmap(bmp, 0f, 0f, null)
                            doc.finishPage(page)
                            written++
                        } finally {
                            bmp.recycle()
                        }
                    }
                    if (written == 0) error("No readable lecture pages found")
                    val shortTs = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val fileName = "InkGlass_Lecture_${written}p_${shortTs}.pdf"
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/InkGlass")
                    }
                    val uri = appCtx.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                        ?: error("Could not create PDF in Documents/InkGlass")
                    appCtx.contentResolver.openOutputStream(uri)?.use { out -> doc.writeTo(out) }
                        ?: error("Could not open PDF stream")
                    if (clearAfterExport) clearPages(appCtx)
                    ExportResult(
                        ok = true,
                        title = "Saved Lecture PDF (${written}p)",
                        subtitle = "$written screen+ink pages \u2022 Documents/InkGlass",
                        contentUri = uri,
                        mimeType = "application/pdf",
                        width = lastW,
                        height = lastH
                    )
                } finally {
                    doc.close()
                }
            }.getOrElse { err ->
                ExportResult(false, "Lecture PDF failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }
}
