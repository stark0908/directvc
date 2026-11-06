package org.webrtc;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;
import android.media.MediaCrypto;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;

/**
 * DirectVC MediaCodec Customizer.
 * Provides custom MediaCodecWrapper configuring:
 * - KEY_PRIORITY = 0 (Realtime) on encoder (Section 4.3)
 * - KEY_INTRA_REFRESH_PERIOD where supported (Section 4.3)
 * - KEY_PRIORITY = 0 and KEY_LOW_LATENCY = 1 on decoder (Section 4.3)
 */
public class DirectVcMediaCodecCustomizer {

    public static class DirectVcMediaCodecWrapperFactory implements MediaCodecWrapperFactory {
        private final boolean isEncoder;

        public DirectVcMediaCodecWrapperFactory(boolean isEncoder) {
            this.isEncoder = isEncoder;
        }

        @Override
        public MediaCodecWrapper createByCodecName(String name) throws IOException {
            MediaCodec codec = MediaCodec.createByCodecName(name);
            return new CustomMediaCodecWrapper(codec, isEncoder);
        }
    }

    private static class CustomMediaCodecWrapper implements MediaCodecWrapper {
        private final MediaCodec codec;
        private final boolean isEncoder;

        public CustomMediaCodecWrapper(MediaCodec codec, boolean isEncoder) {
            this.codec = codec;
            this.isEncoder = isEncoder;
        }

        @Override
        public void configure(MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
            if (isEncoder) {
                // Section 4.3: KEY_PRIORITY = 0 (Realtime)
                try {
                    format.setInteger(MediaFormat.KEY_PRIORITY, 0);
                } catch (Throwable ignored) {}

                // Section 4.3: Intra-refresh where supported, avoiding periodic pulsing
                try {
                    format.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, 30);
                } catch (Throwable ignored) {}
            } else {
                // Section 4.3: KEY_PRIORITY = 0 and KEY_LOW_LATENCY = 1 on decoder
                try {
                    format.setInteger(MediaFormat.KEY_PRIORITY, 0);
                } catch (Throwable ignored) {}

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                    } catch (Throwable ignored) {}
                }
            }
            codec.configure(format, surface, crypto, flags);
        }

        @Override
        public void start() { codec.start(); }
        @Override
        public void flush() { codec.flush(); }
        @Override
        public void stop() { codec.stop(); }
        @Override
        public void release() { codec.release(); }
        @Override
        public int dequeueInputBuffer(long timeoutUs) { return codec.dequeueInputBuffer(timeoutUs); }
        @Override
        public void queueInputBuffer(int index, int offset, int size, long presentationTimeUs, int flags) {
            codec.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
        }
        @Override
        public int dequeueOutputBuffer(MediaCodec.BufferInfo info, long timeoutUs) {
            return codec.dequeueOutputBuffer(info, timeoutUs);
        }
        @Override
        public void releaseOutputBuffer(int index, boolean render) { codec.releaseOutputBuffer(index, render); }
        @Override
        public MediaFormat getInputFormat() { return codec.getInputFormat(); }
        @Override
        public MediaFormat getOutputFormat() { return codec.getOutputFormat(); }
        @Override
        public MediaFormat getOutputFormat(int index) { return codec.getOutputFormat(index); }
        @Override
        public ByteBuffer getInputBuffer(int index) { return codec.getInputBuffer(index); }
        @Override
        public ByteBuffer getOutputBuffer(int index) { return codec.getOutputBuffer(index); }
        @Override
        public Surface createInputSurface() { return codec.createInputSurface(); }
        @Override
        public void setParameters(Bundle params) { codec.setParameters(params); }
        @Override
        public MediaCodecInfo getCodecInfo() { return codec.getCodecInfo(); }
    }

    public static VideoEncoder createEncoder(
        String codecName,
        String mimeTypeName,
        Map<String, String> params,
        EglBase.Context sharedContext
    ) {
        VideoCodecMimeType mimeType = VideoCodecMimeType.valueOf(mimeTypeName);
        MediaCodecWrapperFactory wrapperFactory = new DirectVcMediaCodecWrapperFactory(true);
        Integer surfaceColorFormat = MediaCodecUtils.COLOR_QCOM_FORMATYUV420PackedSemiPlanar32m;
        Integer yuvColorFormat = 21; // COLOR_FormatYUV420SemiPlanar
        int keyFrameIntervalSec = 3600; // Periodic key frames disabled in favor of intra-refresh
        int forcedKeyFrameIntervalMs = 0;
        BitrateAdjuster bitrateAdjuster = new BaseBitrateAdjuster();
        EglBase14.Context egl14Context = (sharedContext instanceof EglBase14.Context) ? (EglBase14.Context) sharedContext : null;

        return new HardwareVideoEncoder(
            wrapperFactory,
            codecName,
            mimeType,
            surfaceColorFormat,
            yuvColorFormat,
            params,
            keyFrameIntervalSec,
            forcedKeyFrameIntervalMs,
            bitrateAdjuster,
            egl14Context
        );
    }

    public static VideoDecoder createDecoder(
        String codecName,
        String mimeTypeName,
        int colorFormat,
        EglBase.Context sharedContext
    ) {
        VideoCodecMimeType mimeType = VideoCodecMimeType.valueOf(mimeTypeName);
        MediaCodecWrapperFactory wrapperFactory = new DirectVcMediaCodecWrapperFactory(false);
        return new AndroidVideoDecoder(
            wrapperFactory,
            codecName,
            mimeType,
            colorFormat,
            sharedContext
        );
    }
}
