/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.media

/** Optional compressed-video consumer. True means the local decoder may be suspended. */
interface EncodedVideoSink {
    fun frame(type: Int, frame: CompressedVideoFrame, pts: Long, receivedAtNs: Long, decryptNs: Long): Boolean =
        frame(type, frame.toByteArray(), pts, receivedAtNs, decryptNs)
    fun configure(type: Int, codec: VideoCodec, data: ByteArray)
    fun frame(type: Int, data: ByteArray, presentationTimeUs: Long): Boolean
    fun frame(type: Int, data: ByteArray, presentationTimeUs: Long, receivedAtNs: Long, decryptNs: Long): Boolean =
        frame(type, data, presentationTimeUs)
    fun recovery(type: Int, request: () -> Unit)
    fun stopped(type: Int)
}
