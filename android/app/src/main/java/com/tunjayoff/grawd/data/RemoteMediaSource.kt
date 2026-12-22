package com.tunjayoff.grawd.data

import android.media.MediaDataSource
import okhttp3.Call
import java.io.IOException

private const val BLOCK_BYTES = 512 * 1024

/**
 * Lets the platform media player read a workstation file through the pinned, authenticated connection.
 * Handing the player a URL instead would put the token into it and bypass the pinning.
 */
class RemoteMediaSource(
    private val api: ApiClient,
    private val path: String,
    private val cwd: String,
    private val size: Long,
) : MediaDataSource() {
    private var block = ByteArray(0)
    private var blockStart = 0L

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var closed = false

    override fun getSize(): Long = size

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= this.size) return -1
        if (position !in blockStart until blockStart + block.size) loadBlock(position)
        val from = (position - blockStart).toInt()
        val count = minOf(size, block.size - from)
        if (count <= 0) return -1 // The file shrank since its size was read
        block.copyInto(buffer, offset, from, from + count)
        return count
    }

    private fun loadBlock(position: Long) {
        val length = minOf(BLOCK_BYTES.toLong(), size - position)
        block = api.fetchRange(path, cwd, ByteRange.From(position, length)) { call ->
            activeCall = call
            if (closed) throw IOException("Player was closed")
        }
        blockStart = position
    }

    /** Not synchronized: it has to interrupt a read that is waiting for the network. */
    override fun close() {
        closed = true
        activeCall?.cancel()
    }
}
