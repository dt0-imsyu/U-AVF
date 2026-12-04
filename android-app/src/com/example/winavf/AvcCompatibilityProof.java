// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Checks decoded pixels from the disposable Linux VM's two UVF1 access units. */
final class AvcCompatibilityProof {
    static final int MAX_BYTES = 4096;
    private static final int SIZE = 128;
    private static final int HEADER_BYTES = 40;
    private static final long FRAME_PERIOD_US = 33333;
    private record Frame(byte[] bytes, long pts) {}

    private AvcCompatibilityProof() {}

    static String decode(byte[] payload) throws IOException {
        ByteBuffer stream = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        Frame[] frames = {readFrame(stream, 1), readFrame(stream, 2)};
        if (stream.hasRemaining()) throw new IOException("Trailing bytes after the two UVF1 records.");
        MediaCodec decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, SIZE, SIZE);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            decoder.configure(format, null, null, 0);
            decoder.start();
            verifyFrames(decoder, frames);
            return decoder.getName();
        } finally {
            decoder.release();
        }
    }

    private static Frame readFrame(ByteBuffer stream, int sequence) throws IOException {
        int offset = stream.position();
        if (stream.remaining() < HEADER_BYTES || stream.getInt(offset) != 0x31465655
                || stream.getShort(offset + 4) != 1 || stream.getShort(offset + 6) != 2
                || stream.getInt(offset + 8) != 1 || stream.getInt(offset + 12) != 1
                || stream.getInt(offset + 16) != sequence || stream.getShort(offset + 20) != SIZE
                || stream.getShort(offset + 22) != SIZE || stream.getInt(offset + 36) != 0)
            throw new IOException("Invalid UVF1 frame header for sequence " + sequence + ".");
        long pts = stream.getLong(offset + 24);
        int length = stream.getInt(offset + 32);
        stream.position(offset + HEADER_BYTES);
        if (pts != sequence * FRAME_PERIOD_US || length <= 0 || length > stream.remaining())
            throw new IOException("Invalid UVF1 frame size or timestamp for sequence " + sequence + ".");
        byte[] data = new byte[length];
        stream.get(data);
        return new Frame(data, pts);
    }

    private static void verifyFrames(MediaCodec decoder, Frame[] frames) throws IOException {
        var output = new MediaCodec.BufferInfo();
        long deadline = SystemClock.elapsedRealtime() + 4000;
        int submitted = 0, verified = 0;
        while (verified < frames.length && SystemClock.elapsedRealtime() < deadline) {
            if (submitted <= frames.length) {
                int index = decoder.dequeueInputBuffer(10_000);
                if (index >= 0) {
                    if (submitted < frames.length) {
                        Frame frame = frames[submitted];
                        ByteBuffer buffer = decoder.getInputBuffer(index);
                        if (buffer == null || buffer.capacity() < frame.bytes().length)
                            throw new IOException("AVC decoder input buffer is unavailable or too small.");
                        buffer.clear();
                        buffer.put(frame.bytes());
                        decoder.queueInputBuffer(index, 0, frame.bytes().length, frame.pts(), 0);
                    } else {
                        decoder.queueInputBuffer(index, 0, 0, 3 * FRAME_PERIOD_US,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    }
                    submitted++;
                }
            }
            int index = decoder.dequeueOutputBuffer(output, 10_000);
            if (index < 0) continue;
            try {
                if (output.size > 0 && (output.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (output.presentationTimeUs != frames[verified].pts())
                        throw new IOException("Decoded AVC frame timestamp or order differs from UVF1.");
                    try (Image image = decoder.getOutputImage(index)) {
                        verifyPixels(image, verified == 0);
                    }
                    verified++;
                }
                if ((output.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            } finally {
                decoder.releaseOutputBuffer(index, false);
            }
        }
        if (verified != frames.length)
            throw new SocketTimeoutException("Decoded and verified " + verified + " of two AVC frames.");
    }

    private static void verifyPixels(Image image, boolean leftIsDark) throws IOException {
        if (image == null || image.getPlanes().length == 0)
            throw new IOException("AVC decoder did not expose decoded pixels.");
        Rect crop = image.getCropRect();
        if (crop.width() != SIZE || crop.height() != SIZE)
            throw new IOException("Decoded AVC crop is not 128×128.");
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer y = plane.getBuffer();
        for (int row : new int[]{32, 64, 96}) {
            int offset = y.position() + (crop.top + row) * plane.getRowStride()
                    + crop.left * plane.getPixelStride();
            int left = y.get(offset + 32 * plane.getPixelStride()) & 255;
            int right = y.get(offset + 96 * plane.getPixelStride()) & 255;
            if (Math.abs(left - (leftIsDark ? 40 : 200)) > 24
                    || Math.abs(right - (leftIsDark ? 200 : 40)) > 24)
                throw new IOException("Decoded AVC pattern did not match (Y=" + left + "/" + right + ").");
        }
    }
}
