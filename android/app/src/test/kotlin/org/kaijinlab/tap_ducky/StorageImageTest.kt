package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class StorageImageTest {
  @Test
  fun formatsAnEmptyFat16ImageWithAValidBootSector() {
    val file = File.createTempFile("tapducky-storage", ".img")
    try {
      assertTrue(StorageImage.formatFat16(file, 64L * 1024 * 1024))
      assertEquals(64L * 1024 * 1024, file.length())
      RandomAccessFile(file, "r").use { raf ->
        val boot = ByteArray(512)
        raf.readFully(boot)
        assertEquals(0x55, boot[510].toInt() and 0xFF)
        assertEquals(0xAA, boot[511].toInt() and 0xFF)
        assertEquals("FAT16", String(boot, 54, 8, Charsets.US_ASCII).trim())
        assertEquals(512, le16(boot, 11))
        assertEquals(4, boot[13].toInt() and 0xFF)
        assertEquals(1, le16(boot, 14))
        assertEquals(2, boot[16].toInt() and 0xFF)
        assertEquals(512, le16(boot, 17))
        assertEquals(0, le16(boot, 19))
        assertEquals(131072, le32(boot, 32))
        val fatSectors = le16(boot, 22)
        assertTrue(fatSectors > 0)
        val fat = ByteArray(4)
        raf.seek(512)
        raf.readFully(fat)
        assertEquals(0xF8, fat[0].toInt() and 0xFF)
        assertEquals(0xFF, fat[1].toInt() and 0xFF)
        assertEquals(0xFF, fat[2].toInt() and 0xFF)
        assertEquals(0xFF, fat[3].toInt() and 0xFF)
        val rootOffset = (1 + 2 * fatSectors).toLong() * 512
        assertTrue(rootOffset < file.length())
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun detectsAndKeepsAnExistingFat16Image() {
    val file = File.createTempFile("tapducky-storage", ".img")
    try {
      assertTrue(StorageImage.ensureFat16(file, 8L * 1024 * 1024))
      assertEquals(8L * 1024 * 1024, file.length())
      assertTrue(StorageImage.hasFat16BootSector(file))
      assertTrue(StorageImage.ensureFat16(file, 8L * 1024 * 1024))
      assertEquals(8L * 1024 * 1024, file.length())
      assertFalse(StorageImage.formatFat16(file, 1024))
    } finally {
      file.delete()
    }
  }

  private fun le16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

  private fun le32(bytes: ByteArray, offset: Int): Int =
    le16(bytes, offset) or (le16(bytes, offset + 2) shl 16)
}
