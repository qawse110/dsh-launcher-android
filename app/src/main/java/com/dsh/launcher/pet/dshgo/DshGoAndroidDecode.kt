package com.dsh.launcher.pet.dshgo

import android.graphics.BitmapFactory

/** Android 安装门最后一步：结构合法后仍要真实解码，防止只伪造 PNG 头/CRC 的图。 */
object DshGoAndroidDecode {
    fun verify(bytes: ByteArray, expectedW: Int, expectedH: Int) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth != expectedW || bounds.outHeight != expectedH || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw DshGoPetException("png-decode", "PNG 无法实际解码或尺寸不符", "重新导出完整、标准的 PNG")
            }
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: throw DshGoPetException("png-decode", "PNG 解码失败", "重新导出完整、标准的 PNG")
            val ok = bmp.width == expectedW && bmp.height == expectedH
            bmp.recycle()
            if (!ok) throw DshGoPetException("png-decode", "PNG 解码尺寸不符", "重新导出完整、标准的 PNG")
        } catch (e: DshGoPetException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw DshGoPetException("png-decode", "PNG 解码内存不足", "缩小图集尺寸或压到单张 16 MiB RGBA 预算内", e)
        } catch (e: Exception) {
            throw DshGoPetException("png-decode", "PNG 解码失败", "重新导出完整、标准的 PNG", e)
        }
    }
}
