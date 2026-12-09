package org.kaijinlab.tap_ducky

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Calendar
import java.util.Locale
import kotlin.math.min

internal data class Fat16Entry(
  val name: String,
  val path: String,
  val sizeBytes: Long,
  val directory: Boolean,
  val modifiedEpochMs: Long?,
  /** Internal only: first cluster of the file or directory data. */
  val firstCluster: Int,
)

internal data class Fat16Listing(
  val totalBytes: Long,
  val usedBytes: Long,
  val freeBytes: Long,
  val fileCount: Int,
  val directoryCount: Int,
  val entries: List<Fat16Entry>,
  val truncated: Boolean,
)

/**
 * Read-only view of a FAT16 image for the storage/loot screen.
 *
 * The TapDucky mass-storage image is written by the host over USB, so this
 * reader accepts long file names, subdirectories, deleted entries and cluster
 * chains produced by common host filesystems. It never writes to the image except
 * through [StorageImage.formatFat16] when the user explicitly resets it.
 */
internal class Fat16Image private constructor(
  private val file: File,
  private val bytesPerSector: Int,
  private val sectorsPerCluster: Int,
  private val reservedSectors: Int,
  private val numFats: Int,
  private val rootEntries: Int,
  private val totalSectors: Int,
  private val fatSectors: Int,
  private val fat: ByteArray,
) {
  private val clusterBytes: Int = bytesPerSector * sectorsPerCluster
  private val rootDirSectors: Int = (rootEntries * DIR_ENTRY_BYTES + bytesPerSector - 1) / bytesPerSector
  private val rootOffset: Long = (reservedSectors + numFats * fatSectors).toLong() * bytesPerSector
  private val dataOffset: Long =
    (reservedSectors + numFats * fatSectors + rootDirSectors).toLong() * bytesPerSector
  private val clusterCount: Int =
    (totalSectors - reservedSectors - numFats * fatSectors - rootDirSectors) / sectorsPerCluster

  private class WalkState(private val maxEntries: Int) {
    val entries = ArrayList<Fat16Entry>()
    var truncated = false
    private var directoryBytes = 0L

    fun add(entry: Fat16Entry) {
      if (entries.size >= maxEntries) {
        truncated = true
        return
      }
      entries.add(entry)
    }

    /**
     * Bound total directory data so a crafted image with many long directory
     * chains cannot monopolize the shared method-channel executor.
     */
    fun consumeDirectory(bytes: Int): Boolean {
      if (directoryBytes + bytes > MAX_TOTAL_DIRECTORY_BYTES) {
        truncated = true
        return false
      }
      directoryBytes += bytes
      return true
    }
  }

  private class PendingLfn {
    val parts = LinkedHashMap<Int, String>()

    fun reset() = parts.clear()

    fun add(ordinal: Int, chunk: String) {
      parts[ordinal] = chunk
    }

    fun assemble(): String? {
      if (parts.isEmpty()) return null
      val last = parts.keys.maxOrNull() ?: return null
      if (last > 20) return null
      val builder = StringBuilder()
      for (i in 1..last) {
        builder.append(parts[i] ?: return null)
      }
      val name = builder.toString()
      return name.ifBlank { null }
    }
  }

  fun list(maxEntries: Int = MAX_LISTED_ENTRIES, maxDepth: Int = MAX_DIRECTORY_DEPTH): Fat16Listing? {
    val state = WalkState(maxEntries)
    try {
      RandomAccessFile(file, "r").use { raf ->
        val visited = HashSet<Int>()
        scanDirectory(raf, null, "", 0, maxDepth, state, visited)
        var usedClusters = 0
        for (cluster in 2 until clusterCount + 2) {
          if (fatEntry(cluster) != 0) usedClusters++
        }
        val usedBytes = usedClusters.toLong() * clusterBytes
        val dataBytes = clusterCount.toLong() * clusterBytes
        val freeBytes = (dataBytes - usedBytes).coerceAtLeast(0)
        val totalBytes = totalSectors.toLong() * bytesPerSector
        return Fat16Listing(
          totalBytes = totalBytes,
          usedBytes = usedBytes,
          freeBytes = freeBytes,
          fileCount = state.entries.count { !it.directory },
          directoryCount = state.entries.count { it.directory },
          entries = state.entries,
          truncated = state.truncated,
        )
      }
    } catch (_: Exception) {
      return null
    }
  }

  /** Copy [entry] out of the image. Returns false for directories or damaged chains. */
  fun export(entry: Fat16Entry, target: File): Boolean {
    if (entry.directory) return false
    target.parentFile?.mkdirs()
    var ok = false
    try {
      RandomAccessFile(file, "r").use { raf ->
        val chain = clusterChain(entry.firstCluster)
        if (entry.sizeBytes > 0 && chain.isEmpty()) return false
        FileOutputStream(target).use { out ->
          var remaining = entry.sizeBytes
          for (cluster in chain) {
            if (remaining <= 0) break
            val data = readCluster(raf, cluster)
            val count = min(remaining, data.size.toLong()).toInt()
            out.write(data, 0, count)
            remaining -= count
          }
          out.flush()
          ok = remaining == 0L
        }
      }
    } catch (_: Exception) {
      ok = false
    }
    if (!ok) target.delete()
    return ok
  }

  private fun scanDirectory(
    raf: RandomAccessFile,
    firstCluster: Int?,
    path: String,
    depth: Int,
    maxDepth: Int,
    state: WalkState,
    visited: MutableSet<Int>,
  ) {
    if (state.truncated) return
    val bytes = readDirectoryBytes(raf, firstCluster) ?: return
    if (!state.consumeDirectory(bytes.size)) return
    val subdirectories = ArrayList<Pair<Int, String>>()
    val lfn = PendingLfn()
    var offset = 0
    while (offset + DIR_ENTRY_BYTES <= bytes.size) {
      val first = u8(bytes, offset)
      if (first == 0x00) break
      if (first == 0xE5) {
        lfn.reset()
        offset += DIR_ENTRY_BYTES
        continue
      }
      val attributes = u8(bytes, offset + 11)
      if (attributes == ATTR_LFN) {
        val ordinal = first and 0x1F
        if (ordinal == 0) {
          lfn.reset()
        } else {
          if (first and 0x40 != 0 || lfn.parts.containsKey(1)) lfn.reset()
          lfn.add(ordinal, readLfnChunk(bytes, offset))
        }
        offset += DIR_ENTRY_BYTES
        continue
      }

      val longName = lfn.assemble()
      lfn.reset()

      if (attributes and ATTR_VOLUME_LABEL != 0) {
        offset += DIR_ENTRY_BYTES
        continue
      }
      val rawBase = ByteArray(8)
      for (i in 0 until 8) rawBase[i] = bytes[offset + i]
      if (rawBase[0].toInt() and 0xFF == 0x05) rawBase[0] = 0xE5.toByte()
      val base = String(rawBase, Charsets.US_ASCII).trimEnd(' ')
      val extension = String(bytes, offset + 8, 3, Charsets.US_ASCII).trimEnd(' ')
      if (base == "." || base == ".." || base.isEmpty()) {
        offset += DIR_ENTRY_BYTES
        continue
      }
      val ntRes = u8(bytes, offset + 12)
      val shortBase = if (ntRes and 0x08 != 0) base.lowercase(Locale.US) else base
      val shortExtension = if (ntRes and 0x10 != 0) extension.lowercase(Locale.US) else extension
      val shortName = if (shortExtension.isEmpty()) shortBase else "$shortBase.$shortExtension"
      val name = longName ?: shortName
      val directory = attributes and ATTR_DIRECTORY != 0
      val firstClusterOfEntry = u16(bytes, offset + 26)
      val size = if (directory) 0L else (u32(bytes, offset + 28).toLong() and 0xFFFFFFFFL)
      val modified = fatTimestamp(u16(bytes, offset + 24), u16(bytes, offset + 22))
      val entryPath = if (path.isEmpty()) name else "$path/$name"
      state.add(
        Fat16Entry(
          name = name,
          path = entryPath,
          sizeBytes = size,
          directory = directory,
          modifiedEpochMs = modified,
          firstCluster = firstClusterOfEntry,
        ),
      )
      if (state.truncated) return
      if (directory && depth < maxDepth && isValidCluster(firstClusterOfEntry)) {
        if (visited.add(firstClusterOfEntry)) subdirectories.add(firstClusterOfEntry to entryPath)
      }
      offset += DIR_ENTRY_BYTES
    }
    for ((cluster, subPath) in subdirectories) {
      scanDirectory(raf, cluster, subPath, depth + 1, maxDepth, state, visited)
    }
  }

  private fun readDirectoryBytes(raf: RandomAccessFile, firstCluster: Int?): ByteArray? {
    if (firstCluster == null) {
      val size = rootEntries * DIR_ENTRY_BYTES
      if (size <= 0 || rootOffset + size > file.length()) return null
      val bytes = ByteArray(size)
      raf.seek(rootOffset)
      raf.readFully(bytes)
      return bytes
    }
    val chain = clusterChain(firstCluster)
    if (chain.isEmpty()) return null
    val maxBytes = min(chain.size.toLong() * clusterBytes, MAX_DIRECTORY_BYTES.toLong()).toInt()
    if (maxBytes <= 0) return null
    val bytes = ByteArray(maxBytes)
    var written = 0
    for (cluster in chain) {
      if (written >= maxBytes) break
      val offset = dataOffset + (cluster - 2).toLong() * clusterBytes
      if (offset < 0 || offset + clusterBytes > file.length()) return null
      val count = min(maxBytes - written, clusterBytes)
      raf.seek(offset)
      raf.readFully(bytes, written, count)
      written += count
    }
    return if (written == bytes.size) bytes else bytes.copyOf(written)
  }

  private fun readCluster(raf: RandomAccessFile, cluster: Int): ByteArray {
    val offset = dataOffset + (cluster - 2).toLong() * clusterBytes
    if (offset < 0 || offset + clusterBytes > file.length()) {
      throw IllegalStateException("Cluster $cluster is outside the image")
    }
    val bytes = ByteArray(clusterBytes)
    raf.seek(offset)
    raf.readFully(bytes)
    return bytes
  }

  private fun clusterChain(first: Int): List<Int> {
    if (!isValidCluster(first)) return emptyList()
    val chain = ArrayList<Int>()
    val seen = HashSet<Int>()
    var cluster = first
    while (isValidCluster(cluster) && seen.add(cluster)) {
      chain.add(cluster)
      if (chain.size > clusterCount) break
      val next = fatEntry(cluster)
      if (next == 0 || next == 1 || next == 0xFFF7 || next >= 0xFFF8) break
      cluster = next
    }
    return chain
  }

  private fun fatEntry(cluster: Int): Int {
    val offset = cluster * 2
    if (offset < 0 || offset + 1 >= fat.size) return 0xFFF8
    return (fat[offset].toInt() and 0xFF) or ((fat[offset + 1].toInt() and 0xFF) shl 8)
  }

  private fun isValidCluster(cluster: Int): Boolean = cluster >= 2 && cluster < clusterCount + 2

  private fun readLfnChunk(bytes: ByteArray, offset: Int): String {
    val builder = StringBuilder(13)
    val positions = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
    for (position in positions) {
      val unit = u16(bytes, offset + position)
      if (unit == 0x0000 || unit == 0xFFFF) break
      builder.append(unit.toChar())
    }
    return builder.toString()
  }

  private fun fatTimestamp(date: Int, time: Int): Long? {
    if (date == 0) return null
    val day = date and 0x1F
    val month = (date shr 5) and 0x0F
    val year = ((date shr 9) and 0x7F) + 1980
    if (month !in 1..12 || day !in 1..31) return null
    val second = (time and 0x1F) * 2
    val minute = (time shr 5) and 0x3F
    val hour = (time shr 11) and 0x1F
    if (hour > 23 || minute > 59 || second > 59) return null
    return Calendar.getInstance().apply {
      clear()
      set(year, month - 1, day, hour, minute, second)
    }.timeInMillis
  }

  companion object {
    private const val DIR_ENTRY_BYTES = 32
    private const val ATTR_VOLUME_LABEL = 0x08
    private const val ATTR_DIRECTORY = 0x10
    private const val ATTR_LFN = 0x0F
    private const val MAX_LISTED_ENTRIES = 2_000
    private const val MAX_DIRECTORY_DEPTH = 8
    private const val MAX_DIRECTORY_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_DIRECTORY_BYTES = 8L * 1024 * 1024
    private const val MAX_FAT_BYTES = 16 * 1024 * 1024

    /** Open [file] when it carries a valid FAT16 boot sector. */
    fun open(file: File): Fat16Image? {
      return try {
        if (!file.isFile || file.length() < 512) return null
        RandomAccessFile(file, "r").use { raf ->
          val boot = ByteArray(512)
          raf.readFully(boot)
          if (u8(boot, 510) != 0x55 || u8(boot, 511) != 0xAA) return null
          if (String(boot, 54, 8, Charsets.US_ASCII).trim() != "FAT16") return null

          val bytesPerSector = u16(boot, 11)
          val sectorsPerCluster = u8(boot, 13)
          val reservedSectors = u16(boot, 14)
          val numFats = u8(boot, 16)
          val rootEntries = u16(boot, 17)
          val totalSectors16 = u16(boot, 19)
          val fatSectors = u16(boot, 22)
          val totalSectors32 = u32(boot, 32).toLong() and 0xFFFFFFFFL
          val totalSectors = (if (totalSectors16 != 0) totalSectors16.toLong() else totalSectors32).toInt()

          if (bytesPerSector !in 512..4096 || !isPowerOfTwo(bytesPerSector)) return null
          if (sectorsPerCluster !in 1..64 || !isPowerOfTwo(sectorsPerCluster)) return null
          if (reservedSectors <= 0 || numFats <= 0 || rootEntries <= 0 || fatSectors <= 0) return null
          if (totalSectors <= 0 || totalSectors.toLong() * bytesPerSector > file.length()) return null

          val fatBytes = fatSectors * bytesPerSector
          if (fatBytes <= 0 || fatBytes > MAX_FAT_BYTES) return null
          val fat = ByteArray(fatBytes)
          raf.seek(reservedSectors.toLong() * bytesPerSector)
          raf.readFully(fat)

          val image = Fat16Image(
            file = file,
            bytesPerSector = bytesPerSector,
            sectorsPerCluster = sectorsPerCluster,
            reservedSectors = reservedSectors,
            numFats = numFats,
            rootEntries = rootEntries,
            totalSectors = totalSectors,
            fatSectors = fatSectors,
            fat = fat,
          )
          if (image.clusterCount < 1 || image.clusterCount > 65_524) return null
          // FAT16 requires a 16-bit entry for every cluster; a truncated FAT
          // would silently report every unmapped cluster as allocated.
          if ((image.clusterCount + 2).toLong() * 2 > fat.size) return null
          image
        }
      } catch (_: Exception) {
        null
      }
    }

    private fun isPowerOfTwo(value: Int): Boolean = value > 0 && (value and (value - 1)) == 0

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    private fun u16(bytes: ByteArray, offset: Int): Int =
      u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Int =
      u16(bytes, offset) or (u16(bytes, offset + 2) shl 16)
  }
}
