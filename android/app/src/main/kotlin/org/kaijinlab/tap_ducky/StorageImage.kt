package org.kaijinlab.tap_ducky

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * App-managed mass-storage image.
 *
 * DuckyScript STORAGE mode needs a disk the target can mount. Android phones
 * cannot hand raw storage to the USB gadget, so TapDucky lends the kernel a
 * private FAT16 image instead. Only this image is ever exposed; phone storage
 * is never reachable through the LUN.
 *
 * FAT16 addresses at most 65,524 clusters, so the cluster size grows with the
 * volume: 512-byte clusters for small images up to 32 KiB clusters at 2 GiB.
 * Larger clusters at the top end also work around the few reserved entries
 * that keep a nominal 2 GiB volume just under the FAT16 cluster limit.
 */
internal object StorageImage {
  const val DEFAULT_SIZE_BYTES: Long = 64L * 1024 * 1024
  const val MIN_SIZE_BYTES: Long = 4L * 1024 * 1024
  const val MAX_SIZE_BYTES: Long = 2L * 1024 * 1024 * 1024
  const val BYTES_PER_SECTOR = 512
  private const val RESERVED_SECTORS = 1
  private const val NUM_FATS = 2
  private const val ROOT_ENTRIES = 512
  private const val ROOT_SECTORS = ROOT_ENTRIES * 32 / BYTES_PER_SECTOR
  private const val MIN_FAT16_CLUSTERS = 4_085
  private const val MAX_FAT16_CLUSTERS = 65_524

  data class Layout(
    val sectorsPerCluster: Int,
    val reservedSectors: Int,
    val fatSectors: Int,
    val clusters: Int,
  )

  /** Create or validate [file]. Returns true when a mountable FAT16 image is ready. */
  fun ensureFat16(file: File, sizeBytes: Long = DEFAULT_SIZE_BYTES): Boolean {
    return try {
      if (file.isFile && file.length() >= MIN_SIZE_BYTES && hasFat16BootSector(file)) {
        true
      } else {
        formatFat16(file, sizeBytes)
      }
    } catch (_: Exception) {
      false
    }
  }

  internal fun hasFat16BootSector(file: File): Boolean {
    if (!file.isFile || file.length() < BYTES_PER_SECTOR) return false
    RandomAccessFile(file, "r").use { raf ->
      val boot = ByteArray(BYTES_PER_SECTOR)
      raf.readFully(boot)
      if (boot[510].toInt() and 0xFF != 0x55 || boot[511].toInt() and 0xFF != 0xAA) return false
      val fatType = String(boot, 54, 8, Charsets.US_ASCII).trim()
      return fatType == "FAT16"
    }
  }

  /**
   * Write a minimal empty FAT16 filesystem sized for [sizeBytes]. The data
   * area stays sparse so the image costs little until the host writes files.
   */
  internal fun formatFat16(file: File, sizeBytes: Long): Boolean {
    if (sizeBytes < MIN_SIZE_BYTES || sizeBytes > MAX_SIZE_BYTES) return false
    val totalSectorsLong = sizeBytes / BYTES_PER_SECTOR
    if (totalSectorsLong <= 0 || totalSectorsLong > Int.MAX_VALUE) return false
    val totalSectors = totalSectorsLong.toInt()
    val layout = chooseLayout(totalSectors) ?: return false

    file.parentFile?.mkdirs()
    RandomAccessFile(file, "rw").use { raf ->
      // Release the old image first so stale host data is not exposed through
      // clusters that the fresh filesystem leaves unallocated.
      raf.setLength(0)
      raf.setLength(sizeBytes)
      raf.seek(0)
      raf.write(bootSector(totalSectors, layout))

      val fat = ByteArray(layout.fatSectors * BYTES_PER_SECTOR)
      val fatBuffer = ByteBuffer.wrap(fat).order(ByteOrder.LITTLE_ENDIAN)
      fatBuffer.putShort(0, 0xFFF8.toShort())
      fatBuffer.putShort(2, 0xFFFF.toShort())
      raf.seek(layout.reservedSectors.toLong() * BYTES_PER_SECTOR)
      raf.write(fat)
      raf.seek((layout.reservedSectors + layout.fatSectors).toLong() * BYTES_PER_SECTOR)
      raf.write(fat)

      val rootOffset =
        (layout.reservedSectors + NUM_FATS * layout.fatSectors).toLong() * BYTES_PER_SECTOR
      val root = ByteArray(ROOT_SECTORS * BYTES_PER_SECTOR)
      // Mirror the boot-sector label so fsck/hosts do not flag a missing
      // volume-label entry.
      val volumeLabel = "TAPDUCKY   ".toByteArray(Charsets.US_ASCII)
      System.arraycopy(volumeLabel, 0, root, 0, volumeLabel.size)
      root[11] = 0x08
      raf.seek(rootOffset)
      raf.write(root)
      raf.fd.sync()
    }
    return true
  }

  /** Layout that [formatFat16] would use, or null for an unsupported size. */
  internal fun layoutForSize(sizeBytes: Long): Layout? {
    if (sizeBytes < MIN_SIZE_BYTES || sizeBytes > MAX_SIZE_BYTES) return null
    val totalSectors = (sizeBytes / BYTES_PER_SECTOR).toInt()
    return chooseLayout(totalSectors)
  }

  private fun chooseLayout(totalSectors: Int): Layout? {
    val preferred = preferredSectorsPerCluster(totalSectors)
    // The preferred size follows the classic FAT16 cluster table; the fallback
    // list keeps unusual custom sizes mountable when a boundary shifts.
    val candidates = intArrayOf(preferred, 1, 2, 4, 8, 16, 32, 64).distinct()
    for (spc in candidates) {
      var reserved = RESERVED_SECTORS
      var attempts = 0
      while (attempts < 32) {
        val layout = computeLayout(totalSectors, spc, reserved) ?: break
        if (layout.clusters <= MAX_FAT16_CLUSTERS) return layout
        // A nominal 2 GiB volume lands a few clusters over the FAT16 limit.
        // Extra reserved sectors shrink the data area without changing the
        // cluster size the host expects for this volume size.
        val excess = layout.clusters - MAX_FAT16_CLUSTERS
        reserved = layout.reservedSectors + excess * spc
        attempts++
      }
    }
    return null
  }

  private fun computeLayout(totalSectors: Int, spc: Int, reserved: Int): Layout? {
    var fatSectors = 1
    var attempts = 0
    while (attempts < 32) {
      val dataSectors = totalSectors - reserved - NUM_FATS * fatSectors - ROOT_SECTORS
      if (dataSectors <= 0) return null
      val clusters = dataSectors / spc
      if (clusters < MIN_FAT16_CLUSTERS) return null
      val needed = ((clusters + 2) * 2 + BYTES_PER_SECTOR - 1) / BYTES_PER_SECTOR
      if (needed <= fatSectors) {
        return Layout(spc, reserved, fatSectors, clusters)
      }
      fatSectors = needed
      attempts++
    }
    return null
  }

  private fun preferredSectorsPerCluster(totalSectors: Int): Int = when {
    totalSectors <= 16_384 -> 1 // <= 8 MiB
    totalSectors <= 65_536 -> 2 // <= 32 MiB
    totalSectors <= 262_144 -> 4 // <= 128 MiB
    totalSectors <= 524_288 -> 8 // <= 256 MiB
    totalSectors <= 1_048_576 -> 16 // <= 512 MiB
    totalSectors <= 2_097_152 -> 32 // <= 1 GiB
    else -> 64 // <= 2 GiB
  }

  private fun bootSector(totalSectors: Int, layout: Layout): ByteArray {
    val boot = ByteArray(BYTES_PER_SECTOR)
    val buffer = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)

    boot[0] = 0xEB.toByte()
    boot[1] = 0x3C
    boot[2] = 0x90.toByte()
    val oem = "TAPDUCKY".toByteArray(Charsets.US_ASCII)
    System.arraycopy(oem, 0, boot, 3, oem.size)

    buffer.putShort(11, BYTES_PER_SECTOR.toShort())
    boot[13] = layout.sectorsPerCluster.toByte()
    buffer.putShort(14, layout.reservedSectors.toShort())
    boot[16] = NUM_FATS.toByte()
    buffer.putShort(17, ROOT_ENTRIES.toShort())
    when {
      totalSectors < 0x10000 -> buffer.putShort(19, totalSectors.toShort())
      else -> buffer.putShort(19, 0)
    }
    boot[21] = 0xF8.toByte()
    buffer.putShort(22, layout.fatSectors.toShort())
    buffer.putShort(24, 32)
    buffer.putShort(26, 64)
    buffer.putInt(28, 0)
    if (totalSectors >= 0x10000) buffer.putInt(32, totalSectors)

    boot[36] = 0x80.toByte()
    boot[38] = 0x29
    buffer.putInt(39, 0x54445059) // "TDPY"
    val label = "TAPDUCKY   ".toByteArray(Charsets.US_ASCII)
    System.arraycopy(label, 0, boot, 43, label.size)
    val type = String.format(Locale.US, "%-8s", "FAT16").toByteArray(Charsets.US_ASCII)
    System.arraycopy(type, 0, boot, 54, type.size)
    boot[510] = 0x55
    boot[511] = 0xAA.toByte()
    return boot
  }
}
