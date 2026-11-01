package com.mediaguardian.core.common.hash

/**
 * Perceptual hashing on a grey patch that the caller has already resized.
 *
 * Keeping the pixel buffer as an input (rather than a Bitmap) is deliberate: the grouping logic
 * then runs in plain JVM tests, and the Android decode step stays in one adapter.
 */
object PerceptualHash {

    /** dHash needs one extra column so every comparison is a neighbour pair. */
    const val DHASH_COLUMNS = 9
    const val DHASH_ROWS = 8

    /**
     * 64-bit difference hash. Bit (row, col) is set when the left neighbour is brighter,
     * which makes the result invariant to uniform brightness changes.
     */
    fun dHash(gray: IntArray, columns: Int = DHASH_COLUMNS, rows: Int = DHASH_ROWS): Long {
        require(gray.size >= columns * rows) {
            "expected at least ${columns * rows} pixels, got ${gray.size}"
        }
        var hash = 0L
        var bit = 0
        for (y in 0 until rows) {
            for (x in 0 until columns - 1) {
                val left = gray[y * columns + x]
                val right = gray[y * columns + x + 1]
                if (left > right) hash = hash or (1L shl bit)
                bit++
            }
        }
        return hash
    }

    object Grid {
        /**
         * Nearest-neighbour resample of an already-decoded grey patch. Sampling the 64x64 quality
         * patch down to the 9x8 hash grid costs nothing and saves a second bitmap decode per image,
         * which is the single hottest cost in a library scan.
         */
        fun downsample(gray: IntArray, srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): IntArray {
            val out = IntArray(dstWidth * dstHeight)
            for (y in 0 until dstHeight) {
                val srcY = (y.toLong() * srcHeight / dstHeight).coerceAtMost((srcHeight - 1).toLong()).toInt()
                for (x in 0 until dstWidth) {
                    val srcX = (x.toLong() * srcWidth / dstWidth).coerceAtMost((srcWidth - 1).toLong()).toInt()
                    out[y * dstWidth + x] = gray[srcY * srcWidth + srcX]
                }
            }
            return out
        }
    }

    /** aHash over the same grid; weaker than dHash but useful as a second vote. */
    fun aHash(gray: IntArray, columns: Int = DHASH_COLUMNS, rows: Int = DHASH_ROWS): Long {
        require(gray.size >= columns * rows) { "buffer too small" }
        var sum = 0L
        for (i in 0 until columns * rows) sum += gray[i]
        val mean = sum / (columns * rows)
        var hash = 0L
        for (i in 0 until columns * rows) {
            if (gray[i] > mean) hash = hash or (1L shl i)
        }
        return hash
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /**
     * Single-linkage grouping over a Hamming matrix. Returns index groups, largest first,
     * and leaves every unmatched index out so callers keep the original list intact.
     */
    fun groupByDistance(hashes: List<Long>, maxDistance: Int): List<List<Int>> {
        if (hashes.size < 2) return emptyList()
        val parent = IntArray(hashes.size) { it }

        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var cursor = x
            while (cursor != root) {
                val next = parent[cursor]
                parent[cursor] = root
                cursor = next
            }
            return root
        }

        for (i in hashes.indices) {
            for (j in i + 1 until hashes.size) {
                if (hammingDistance(hashes[i], hashes[j]) <= maxDistance) {
                    val ri = find(i)
                    val rj = find(j)
                    if (ri != rj) parent[rj] = ri
                }
            }
        }

        val buckets = LinkedHashMap<Int, MutableList<Int>>()
        for (i in hashes.indices) {
            buckets.getOrPut(find(i)) { ArrayList() }.add(i)
        }
        return buckets.values.filter { it.size > 1 }.sortedByDescending { it.size }
    }
}
