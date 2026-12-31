package com.dualplane.inkglass

import android.graphics.Bitmap
import android.graphics.Color
import com.dualplane.inkglass.export.LecturePdfStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class InkGlassV1411LectureExportTest {

    @Test
    fun lecturePdfStoreAppendsStreamsAndClearsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        LecturePdfStore.clearPages(ctx)
        assertEquals(0, LecturePdfStore.pageCount(ctx))

        val bmp1 = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        val bmp2 = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            assertEquals(1, LecturePdfStore.appendBitmapSync(ctx, bmp1))
            Thread.sleep(5)
            assertEquals(2, LecturePdfStore.appendBitmapSync(ctx, bmp2))
        } finally {
            bmp1.recycle()
            bmp2.recycle()
        }

        val outPdf = File(ctx.cacheDir, "test_lecture.pdf")
        if (outPdf.exists()) outPdf.delete()
        val pagesWritten = LecturePdfStore.writeLecturePdfToFile(ctx, outPdf)
        assertEquals(2, pagesWritten)
        assertTrue(outPdf.exists() && outPdf.length() > 100L)

        val cleared = LecturePdfStore.clearPages(ctx)
        assertEquals(2, cleared)
        assertEquals(0, LecturePdfStore.pageCount(ctx))
        outPdf.delete()
    }
}
