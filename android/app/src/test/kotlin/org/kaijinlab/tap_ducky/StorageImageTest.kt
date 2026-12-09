package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
  fun choosesFat16CompatibleClusterSizesAcrossTheSizeRange() {
    val formatted = linkedMapOf(
      64L to 4,
      128L to 4,
      256L to 8,
      512L to 16,
    )
    for ((mebibytes, expectedSectorsPerCluster) in formatted) {
      val size = mebibytes * 1024 * 1024
      val layout = StorageImage.layoutForSize(size)
      assertNotNull("no layout for $mebibytes MiB", layout)
      assertEquals(expectedSectorsPerCluster, layout!!.sectorsPerCluster)
      assertTrue(layout.clusters in 4_085..65_524)
      val file = newImage()
      try {
        assertTrue("format $mebibytes MiB", StorageImage.formatFat16(file, size))
        val boot = readBoot(file)
        assertEquals(expectedSectorsPerCluster, boot.sectorsPerCluster)
        assertEquals(layout.reservedSectors, boot.reservedSectors)
        assertEquals(layout.fatSectors, boot.fatSectors)
        assertEquals(layout.clusters, boot.clusters)
        assertNotNull(Fat16Image.open(file))
        assertNotNull(Fat16Image.open(file)!!.list())
      } finally {
        file.delete()
      }
    }
    for ((mebibytes, expectedSectorsPerCluster) in linkedMapOf(1024L to 32, 2048L to 64)) {
      val layout = StorageImage.layoutForSize(mebibytes * 1024 * 1024)
      assertNotNull("no layout for $mebibytes MiB", layout)
      assertEquals(expectedSectorsPerCluster, layout!!.sectorsPerCluster)
      assertTrue(layout.clusters in 4_085..65_524)
    }
  }

  @Test
  fun aNominalTwoGigabyteImageStaysUnderTheFat16ClusterLimit() {
    val layout = StorageImage.layoutForSize(StorageImage.MAX_SIZE_BYTES)
    assertNotNull(layout)
    assertEquals(64, layout!!.sectorsPerCluster)
    assertTrue(layout.reservedSectors > 1)
    assertEquals(65_524, layout.clusters)
  }

  @Test
  fun formatsAndReopensATwoGigabyteImage() {
    val file = newImage()
    try {
      assertTrue(StorageImage.formatFat16(file, StorageImage.MAX_SIZE_BYTES))
      val boot = readBoot(file)
      assertEquals(64, boot.sectorsPerCluster)
      assertTrue(boot.reservedSectors > 1)
      assertEquals(65_524, boot.clusters)
      assertNotNull(Fat16Image.open(file))
      assertNotNull(Fat16Image.open(file)!!.list())
    } finally {
      file.delete()
    }
  }

  @Test
  fun rejectsSizesOutsideTheFat16Range() {
    val file = newImage()
    try {
      assertFalse(StorageImage.formatFat16(file, 3L * 1024 * 1024))
      assertFalse(StorageImage.formatFat16(file, StorageImage.MAX_SIZE_BYTES + 512))
      assertTrue(StorageImage.formatFat16(file, StorageImage.MIN_SIZE_BYTES))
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

  private fun newImage(): File =
    File.createTempFile("tapducky-storage", ".img").apply { deleteOnExit() }

  private data class BootInfo(
    val bytesPerSector: Int,
    val sectorsPerCluster: Int,
    val reservedSectors: Int,
    val numFats: Int,
    val rootEntries: Int,
    val fatSectors: Int,
    val totalSectors: Int,
  ) {
    private val rootDirSectors =
      (rootEntries * 32 + bytesPerSector - 1) / bytesPerSector
    val clusters: Int =
      (totalSectors - reservedSectors - numFats * fatSectors - rootDirSectors) / sectorsPerCluster
  }

  private fun readBoot(file: File): BootInfo = RandomAccessFile(file, "r").use { raf ->
    val boot = ByteArray(512)
    raf.readFully(boot)
    val totalSectors16 = le16(boot, 19)
    BootInfo(
      bytesPerSector = le16(boot, 11),
      sectorsPerCluster = boot[13].toInt() and 0xFF,
      reservedSectors = le16(boot, 14),
      numFats = boot[16].toInt() and 0xFF,
      rootEntries = le16(boot, 17),
      fatSectors = le16(boot, 22),
      totalSectors = if (totalSectors16 != 0) totalSectors16 else le32(boot, 32),
    )
  }

  private fun le16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

  private fun le32(bytes: ByteArray, offset: Int): Int =
    le16(bytes, offset) or (le16(bytes, offset + 2) shl 16)
}
