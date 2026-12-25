package com.vibevault.app.data.lyrics

/**
 * Deterministic O(log n) binary-search lookup from playback timestamp -> active lyric line index.
 */
class LyricLineLookup<T>(
    lines: List<T>,
    startTimeMsOf: (T) -> Long,
    isSkip: ((T) -> Boolean)? = null,
) {
    private val startTimes: LongArray
    private val originalIndices: IntArray

    val size: Int get() = startTimes.size

    init {
        val times = ArrayList<Long>(lines.size)
        val indices = ArrayList<Int>(lines.size)
        for (i in lines.indices) {
            if (isSkip != null && isSkip(lines[i])) continue
            val t = startTimeMsOf(lines[i])
            if (t < 0L) continue
            times.add(t)
            indices.add(i)
        }
        val order = indices.indices.sortedBy { times[it] }
        this.startTimes = LongArray(order.size) { times[order[it]] }
        this.originalIndices = IntArray(order.size) { indices[order[it]] }
    }

    fun activeIndexAt(positionMs: Long): Int {
        var low = 0
        var high = startTimes.size - 1
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (startTimes[mid] <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (result == -1) -1 else originalIndices[result]
    }
}
