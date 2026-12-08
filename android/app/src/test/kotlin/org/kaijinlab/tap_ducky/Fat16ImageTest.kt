package org.kaijinlab.tap_ducky

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class Fat16ImageTest {
  @Test
  fun listsAndExportsAFileWrittenByAHost() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeShortEntry(image, bp, 0, "HELLO   TXT", attr = 0x20, cluster = 2, size = 5)
      writeFat(image, bp, 2, 0xFFFF)
      writeCluster(image, bp, 2, "hello".toByteArray())

      val reader = Fat16Image.open(image)
      assertNotNull(reader)
      val listing = reader!!.list()
      assertNotNull(listing)
      assertEquals(1, listing!!.fileCount)
      assertEquals(0, listing.directoryCount)
      assertEquals(bp.clusterBytes.toLong(), listing.usedBytes)
      assertEquals(8L * 1024 * 1024, listing.totalBytes)
      assertTrue(listing.freeBytes > 0)
      assertFalse(listing.truncated)

      val entry = listing.entries.single()
      assertEquals("HELLO.TXT", entry.name)
      assertEquals("HELLO.TXT", entry.path)
      assertEquals(5L, entry.sizeBytes)
      assertFalse(entry.directory)
      assertNull(entry.modifiedEpochMs)

      val target = File.createTempFile("tapducky-export", ".bin")
      try {
        assertTrue(reader.export(entry, target))
        assertArrayEquals("hello".toByteArray(), target.readBytes())
      } finally {
        target.delete()
      }
    } finally {
      image.delete()
    }
  }

  @Test
  fun readsLongNamesAndSubdirectories() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeLfnEntry(image, bp, 0, ordinal = 1, chunk = "Long Name.txt", last = true)
      writeShortEntry(image, bp, 1, "LONGNA~1TXT", attr = 0x20, cluster = 2, size = 4)
      writeFat(image, bp, 2, 0xFFFF)
      writeCluster(image, bp, 2, "data".toByteArray())

      writeShortEntry(image, bp, 2, "LOGS       ", attr = 0x10, cluster = 3, size = 0)
      writeFat(image, bp, 3, 0xFFFF)
      writeShortEntryInCluster(image, bp, 3, 0, ".          ", attr = 0x10, cluster = 3, size = 0)
      writeShortEntryInCluster(image, bp, 3, 1, "..         ", attr = 0x10, cluster = 0, size = 0)
      writeShortEntryInCluster(image, bp, 3, 2, "OUT     TXT", attr = 0x20, cluster = 4, size = 3)
      writeFat(image, bp, 4, 0xFFFF)
      writeCluster(image, bp, 4, "abc".toByteArray())

      val listing = Fat16Image.open(image)!!.list()!!
      assertEquals(2, listing.fileCount)
      assertEquals(1, listing.directoryCount)
      val byPath = listing.entries.associateBy { it.path }
      assertEquals("Long Name.txt", byPath["Long Name.txt"]?.name)
      assertEquals(4L, byPath["Long Name.txt"]?.sizeBytes)
      assertTrue(byPath["LOGS"]?.directory == true)
      assertEquals(3L, byPath["LOGS/OUT.TXT"]?.sizeBytes)
      assertEquals(bp.clusterBytes.toLong() * 3, listing.usedBytes)
    } finally {
      image.delete()
    }
  }

  @Test
  fun joinsMultiPartLongNames() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeLfnEntry(image, bp, 0, ordinal = 2, chunk = "txt", last = true)
      writeLfnEntry(image, bp, 1, ordinal = 1, chunk = "host-persist.", last = false)
      writeShortEntry(image, bp, 2, "HOST-P~1TXT", attr = 0x20, cluster = 2, size = 1)
      writeFat(image, bp, 2, 0xFFFF)
      writeCluster(image, bp, 2, byteArrayOf(0x41))

      val entry = Fat16Image.open(image)!!.list()!!.entries.single()
      assertEquals("host-persist.txt", entry.name)
      assertEquals("host-persist.txt", entry.path)
    } finally {
      image.delete()
    }
  }

  @Test
  fun skipsDeletedEntriesAndVolumeLabels() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeShortEntry(image, bp, 0, "TAPDUCKY   ", attr = 0x08, cluster = 0, size = 0)
      writeShortEntry(image, bp, 1, "GONE    TXT", attr = 0x20, cluster = 2, size = 3, deleted = true)
      writeShortEntry(image, bp, 2, "KEEP    TXT", attr = 0x20, cluster = 3, size = 2)
      writeFat(image, bp, 3, 0xFFFF)
      writeCluster(image, bp, 3, "ok".toByteArray())

      val listing = Fat16Image.open(image)!!.list()!!
      assertEquals(1, listing.fileCount)
      assertEquals(0, listing.directoryCount)
      assertEquals("KEEP.TXT", listing.entries.single().name)
    } finally {
      image.delete()
    }
  }

  @Test
  fun followsAFileClusterChainAcrossClusters() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      val payload = ByteArray(bp.clusterBytes + 5) { (it % 251).toByte() }
      writeShortEntry(image, bp, 0, "CHAIN   BIN", attr = 0x20, cluster = 2, size = payload.size.toLong())
      writeFat(image, bp, 2, 3)
      writeFat(image, bp, 3, 0xFFFF)
      writeCluster(image, bp, 2, payload.copyOfRange(0, bp.clusterBytes))
      writeCluster(image, bp, 3, payload.copyOfRange(bp.clusterBytes, payload.size))

      val entry = Fat16Image.open(image)!!.list()!!.entries.single()
      val target = File.createTempFile("tapducky-chain", ".bin")
      try {
        assertTrue(Fat16Image.open(image)!!.export(entry, target))
        assertArrayEquals(payload, target.readBytes())
      } finally {
        target.delete()
      }
    } finally {
      image.delete()
    }
  }

  @Test
  fun capsListingsAtTheRequestedMaximum() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      for (i in 0 until 3) {
        writeShortEntry(image, bp, i, "FILE$i   TXT", attr = 0x20, cluster = 0, size = 0)
      }
      val listing = Fat16Image.open(image)!!.list(maxEntries = 2)!!
      assertTrue(listing.truncated)
      assertEquals(2, listing.entries.size)
    } finally {
      image.delete()
    }
  }

  @Test
  fun aCyclicClusterChainTerminatesAndFailsExport() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeShortEntry(
        image,
        bp,
        0,
        "LOOP    BIN",
        attr = 0x20,
        cluster = 2,
        size = bp.clusterBytes.toLong() * 3,
      )
      writeFat(image, bp, 2, 3)
      writeFat(image, bp, 3, 2)
      writeCluster(image, bp, 2, ByteArray(bp.clusterBytes) { 1 })
      writeCluster(image, bp, 3, ByteArray(bp.clusterBytes) { 2 })

      val reader = Fat16Image.open(image)!!
      val entry = reader.list()!!.entries.single()
      val target = File.createTempFile("tapducky-cycle", ".bin")
      try {
        assertFalse(reader.export(entry, target))
        assertFalse(target.exists())
      } finally {
        target.delete()
      }
    } finally {
      image.delete()
    }
  }

  @Test
  fun rejectsImagesWhoseFatCannotCoverAllClusters() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      RandomAccessFile(image, "rw").use { raf ->
        raf.seek(22)
        raf.write(byteArrayOf(1, 0))
      }
      assertNull(Fat16Image.open(image))
    } finally {
      image.delete()
    }
  }

  @Test
  fun reformattingWipesPreviousDirectoryEntries() {
    val image = newImage()
    try {
      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val bp = BootParams.read(image)
      writeShortEntry(image, bp, 0, "SECRET  TXT", attr = 0x20, cluster = 2, size = 6)
      writeFat(image, bp, 2, 0xFFFF)
      writeCluster(image, bp, 2, "secret".toByteArray())
      assertEquals(1, Fat16Image.open(image)!!.list()!!.fileCount)

      assertTrue(StorageImage.formatFat16(image, 8L * 1024 * 1024))
      val listing = Fat16Image.open(image)!!.list()
      assertNotNull(listing)
      val checked = listing!!
      assertTrue(checked.entries.isEmpty())
      assertEquals(0L, checked.usedBytes)
    } finally {
      image.delete()
    }
  }

  @Test
  fun rejectsFilesWithoutAFat16BootSector() {
    val file = newImage()
    try {
      file.writeBytes(ByteArray(4096))
      assertNull(Fat16Image.open(file))
      assertNull(Fat16Image.open(File("/does/not/exist")))
    } finally {
      file.delete()
    }
  }

  private fun newImage(): File =
    File.createTempFile("tapducky-fat16", ".img").apply { deleteOnExit() }

  private fun writeShortEntry(
    image: File,
    bp: BootParams,
    index: Int,
    name83: String,
    attr: Int,
    cluster: Int,
    size: Long,
    deleted: Boolean = false,
  ) {
    check(name83.length == 11) { "8.3 name must be 11 characters: '$name83'" }
    val bytes = shortEntry(name83, attr, cluster, size)
    if (deleted) bytes[0] = 0xE5.toByte()
    RandomAccessFile(image, "rw").use { raf ->
      raf.seek(bp.rootOffset + index.toLong() * 32)
      raf.write(bytes)
    }
  }

  private fun writeShortEntryInCluster(
    image: File,
    bp: BootParams,
    dirCluster: Int,
    index: Int,
    name83: String,
    attr: Int,
    cluster: Int,
    size: Long,
  ) {
    RandomAccessFile(image, "rw").use { raf ->
      raf.seek(bp.clusterOffset(dirCluster) + index.toLong() * 32)
      raf.write(shortEntry(name83, attr, cluster, size))
    }
  }

  private fun shortEntry(name83: String, attr: Int, cluster: Int, size: Long): ByteArray {
    val bytes = ByteArray(32)
    name83.toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
    bytes[11] = attr.toByte()
    put16(bytes, 26, cluster)
    put32(bytes, 28, size)
    return bytes
  }

  private fun writeLfnEntry(
    image: File,
    bp: BootParams,
    index: Int,
    ordinal: Int,
    chunk: String,
    last: Boolean,
  ) {
    val bytes = ByteArray(32)
    bytes[0] = ((if (last) 0x40 else 0) or ordinal).toByte()
    bytes[11] = 0x0F
    val units = chunk.map { it.code }
    val positions = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
    for ((i, position) in positions.withIndex()) {
      val value = units.getOrElse(i) { 0x0000 }
      put16(bytes, position, value)
    }
    RandomAccessFile(image, "rw").use { raf ->
      raf.seek(bp.rootOffset + index.toLong() * 32)
      raf.write(bytes)
    }
  }

  private fun writeFat(image: File, bp: BootParams, cluster: Int, value: Int) {
    RandomAccessFile(image, "rw").use { raf ->
      raf.seek(bp.fatOffset(cluster))
      raf.write(byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte()))
    }
  }

  private fun writeCluster(image: File, bp: BootParams, cluster: Int, data: ByteArray) {
    RandomAccessFile(image, "rw").use { raf ->
      raf.seek(bp.clusterOffset(cluster))
      raf.write(data)
    }
  }

  private fun put16(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = (value and 0xFF).toByte()
    bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
  }

  private fun put32(bytes: ByteArray, offset: Int, value: Long) {
    bytes[offset] = (value and 0xFF).toByte()
    bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    bytes[offset + 2] = ((value shr 16) and 0xFF).toByte()
    bytes[offset + 3] = ((value shr 24) and 0xFF).toByte()
  }

  private class BootParams(
    val bytesPerSector: Int,
    val sectorsPerCluster: Int,
    val reservedSectors: Int,
    val numFats: Int,
    val rootEntries: Int,
    val fatSectors: Int,
  ) {
    val clusterBytes: Int = bytesPerSector * sectorsPerCluster
    val rootOffset: Long = (reservedSectors + numFats * fatSectors).toLong() * bytesPerSector
    private val rootDirSectors = (rootEntries * 32 + bytesPerSector - 1) / bytesPerSector
    private val dataOffset =
      (reservedSectors + numFats * fatSectors + rootDirSectors).toLong() * bytesPerSector

    fun fatOffset(cluster: Int): Long = reservedSectors.toLong() * bytesPerSector + cluster * 2L

    fun clusterOffset(cluster: Int): Long =
      dataOffset + (cluster - 2).toLong() * clusterBytes

    companion object {
      fun read(file: File): BootParams = RandomAccessFile(file, "r").use { raf ->
        val boot = ByteArray(512)
        raf.readFully(boot)
        BootParams(
          bytesPerSector = le16(boot, 11),
          sectorsPerCluster = boot[13].toInt() and 0xFF,
          reservedSectors = le16(boot, 14),
          numFats = boot[16].toInt() and 0xFF,
          rootEntries = le16(boot, 17),
          fatSectors = le16(boot, 22),
        )
      }

      private fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
  }
}
