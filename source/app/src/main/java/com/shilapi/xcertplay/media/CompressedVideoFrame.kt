/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.media

import java.io.Closeable

/** Borrowed during callbacks. Async consumers retain once and close on send/drop/shutdown. */
interface CompressedVideoFrame : Closeable {
    val size: Int
    fun retain(): CompressedVideoFrame
    fun isRandomAccess(codec: VideoCodec): Boolean
    fun toByteArray(): ByteArray
}
class HeapVideoFrame(private val bytes: ByteArray) : CompressedVideoFrame {
    override val size get() = bytes.size
    override fun retain() = this
    override fun isRandomAccess(codec: VideoCodec) = MediaCodecSupport.isRandomAccess(bytes, codec)
    override fun toByteArray() = bytes
    override fun close() = Unit
}
interface VideoFrameDecoder : Closeable {
    val name: String
    fun decode(counter: Long, header: ByteArray, body: ByteArray, size: Int): CompressedVideoFrame
}
