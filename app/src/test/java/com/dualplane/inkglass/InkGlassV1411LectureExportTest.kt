package com.dualplane.inkglass

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.dualplane.inkglass.export.InkExporter
import com.dualplane.inkglass.export.LecturePdfStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class InkGlassV1411LectureExportTest {

    @Test
    fun lecturePdfStoreAppendsDownscalesDecodesAndClearsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        LecturePdfStore.clearPages(ctx)
        assertEquals(0, LecturePdfStore.pageCount(ctx))

        val bmp1 = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        val bmp2 = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            assertEquals(1, LecturePdfStore.appendBitmapSync(ctx, bmp1))
            Thread.sleep(5)
            assertEquals(2, LecturePdfStore.appendBitmapSync(ctx, bmp2))
        } finally {
            bmp1.recycle()
            bmp2.recycle()
        }

        val files = LecturePdfStore.listPageFiles(ctx)
        assertEquals(2, files.size)
        assertTrue(files[0].length() > 100L)
        assertTrue(files[1].length() > 100L)

        // Verify page 2 was downscaled to <=1920px on disk for zero-RAM streaming
        val decoded1 = BitmapFactory.decodeFile(files[0].absolutePath)
        val decoded2 = BitmapFactory.decodeFile(files[1].absolutePath)
        assertNotNull(decoded1)
        assertNotNull(decoded2)
        assertEquals(120, decoded1!!.width)
        assertEquals(80, decoded1.height)
        assertEquals(1920, decoded2!!.width)
        assertEquals(960, decoded2.height)
        decoded1.recycle()
        decoded2.recycle()

        val cleared = LecturePdfStore.clearPages(ctx)
        assertEquals(2, cleared)
        assertEquals(0, LecturePdfStore.pageCount(ctx))
    }

    @Test
    fun samsungNotesPackageCheckSafeWhenNotInstalled() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(InkExporter.isSamsungNotesInstalled(ctx))
    }
}
