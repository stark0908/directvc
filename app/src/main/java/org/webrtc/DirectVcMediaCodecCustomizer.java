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
import com.directvc.media.VideoConfig;

/**
 * DirectVC MediaCodec Customizer.
 * Provides custom MediaCodecWrapper configuring:
 * - KEY_PRIORITY = 0 (Realtime) on encoder (Section 4.3)
 * - KEY_INTRA_REFRESH_PERIOD only where supported (Section 3.4)
 * - KEY_PRIORITY = 0 and KEY_LOW_LATENCY = 1 only where supported on decoder (Section 3.4)
 * - Reset and retry on configure rejection without optional keys (Section 3.4)
 * - TEXTURE_COLOR_FORMATS surface format selection (Section 3.3)
 */
public class DirectVcMediaCodecCustomizer {

    private static volatile MediaCodec activeEncoderCodec = null;

    public static void requestSyncFrame(Bundle params) {
        MediaCodec codec = activeEncoderCodec;
        if (codec != null) {
            try {
                codec.setParameters(params);
            } catch (Throwable ignored) {}
        }
    }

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
            if (isEncoder) {
                activeEncoderCodec = codec;
            }
        }

        @Override
        public void configure(MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
            MediaCodecInfo codecInfo = null;
            try {
                codecInfo = codec.getCodecInfo();
            } catch (Throwable ignored) {}

            String mime = format.getString(MediaFormat.KEY_MIME);
            MediaCodecInfo.CodecCapabilities caps = null;
            if (codecInfo != null && mime != null) {
                try {
                    caps = codecInfo.getCapabilitiesForType(mime);
                } catch (Throwable ignored) {}
            }

            boolean canIntraRefresh = isEncoder && caps != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh);

            boolean canLowLatency = !isEncoder && caps != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);

            // Baseline priority
            try {
                format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            } catch (Throwable ignored) {}

            if (isEncoder) {
                try {
                    format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, VideoConfig.KEYFRAME_INTERVAL_SEC);
                } catch (Throwable ignored) {}
            }

            if (canIntraRefresh && VideoConfig.INTRA_REFRESH_PERIOD_FRAMES > 0) {
                try {
                    format.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, VideoConfig.INTRA_REFRESH_PERIOD_FRAMES);
                } catch (Throwable ignored) {}
            }

            if (canLowLatency) {
                try {
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                } catch (Throwable ignored) {}
            }

            try {
                codec.configure(format, surface, crypto, flags);
            } catch (Throwable configureError) {
                // Section 3.4: Reset codec, remove optional settings, and retry configuration once
                try {
                    codec.reset();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        format.removeKey(MediaFormat.KEY_INTRA_REFRESH_PERIOD);
                        format.removeKey(MediaFormat.KEY_LOW_LATENCY);
                        format.removeKey(MediaFormat.KEY_PRIORITY);
                    }
                    codec.configure(format, surface, crypto, flags);
                } catch (Throwable retryError) {
                    if (configureError instanceof RuntimeException) {
                        throw (RuntimeException) configureError;
                    }
                    throw new RuntimeException("MediaCodec configure failed", configureError);
                }
            }
        }

        @Override
        public void start() { codec.start(); }
        @Override
        public void flush() { codec.flush(); }
        @Override
        public void stop() { codec.stop(); }
        @Override
        public void release() {
            if (isEncoder && activeEncoderCodec == codec) {
                activeEncoderCodec = null;
            }
            codec.release();
        }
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

        MediaCodecInfo codecInfo = findCodecInfo(codecName);
        MediaCodecInfo.CodecCapabilities capabilities = null;
        if (codecInfo != null) {
            try {
                capabilities = codecInfo.getCapabilitiesForType(mimeType.mimeType());
            } catch (Throwable ignored) {}
        }

        // Section 3.3: Use COLOR_FormatSurface through TEXTURE_COLOR_FORMATS
        Integer surfaceColorFormat = capabilities != null
            ? MediaCodecUtils.selectColorFormat(MediaCodecUtils.TEXTURE_COLOR_FORMATS, capabilities)
            : null;
        Integer yuvColorFormat = capabilities != null
            ? MediaCodecUtils.selectColorFormat(MediaCodecUtils.ENCODER_COLOR_FORMATS, capabilities)
            : 21; // COLOR_FormatYUV420SemiPlanar

        int keyFrameIntervalSec = 10; // 10-second hybrid safety frames (DESIGN.md Section 9.5)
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

    private static MediaCodecInfo findCodecInfo(String name) {
        if (name == null) return null;
        try {
            int numCodecs = android.media.MediaCodecList.getCodecCount();
            for (int i = 0; i < numCodecs; i++) {
                MediaCodecInfo info = android.media.MediaCodecList.getCodecInfoAt(i);
                if (info != null && name.equalsIgnoreCase(info.getName())) {
                    return info;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
