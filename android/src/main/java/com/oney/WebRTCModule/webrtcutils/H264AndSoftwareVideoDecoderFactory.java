package com.oney.WebRTCModule.webrtcutils;

import androidx.annotation.Nullable;

import org.webrtc.EglBase;
import org.webrtc.SteadyVideoDecoderFactory;
import org.webrtc.VideoCodecInfo;
import org.webrtc.VideoDecoder;
import org.webrtc.VideoDecoderFactory;
import org.webrtc.VideoDecoderFallback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * This is a custom video decoder factory for WebRTC which behaves similarly
 * to the default one in iOS. It supports the following codecs:
 *
 * - In hardware: H.264 (high, baseline), in software when no hardware decoder can start
 * - In software: VP8, VP9, AV1
 */
public class H264AndSoftwareVideoDecoderFactory implements VideoDecoderFactory {
    private final VideoDecoderFactory hardwareVideoDecoderFactory;
    private final VideoDecoderFactory platformSoftwareVideoDecoderFactory;
    private final VideoDecoderFactory softwareVideoDecoderFactory;

    public H264AndSoftwareVideoDecoderFactory(@Nullable EglBase.Context eglContext) {
        // libwebrtc's hardware decoders, with frames that arrive late after resent packets shown
        // rather than dropped.
        this.hardwareVideoDecoderFactory = new SteadyVideoDecoderFactory(eglContext);
        // The same for the platform's software decoders: libwebrtc's own have no H.264.
        this.platformSoftwareVideoDecoderFactory = SteadyVideoDecoderFactory.platformSoftware(eglContext);
        this.softwareVideoDecoderFactory = new SoftwareVideoDecoderFactoryProxy();
    }

    @Nullable
    @Override
    public VideoDecoder createDecoder(VideoCodecInfo codecInfo) {
        if (codecInfo.name.equalsIgnoreCase("H264")) {
            VideoDecoder hardware = this.hardwareVideoDecoderFactory.createDecoder(codecInfo);
            VideoDecoder software = this.platformSoftwareVideoDecoderFactory.createDecoder(codecInfo);
            if (hardware != null && software != null) {
                // Paired as libwebrtc's DefaultVideoDecoderFactory pairs them: software takes over
                // when the hardware decoder cannot start, as when other players hold every one the
                // phone has, or fails keyframe after keyframe. Without it the picture stays black
                // while the sound plays.
                return new VideoDecoderFallback(software, hardware);
            }
            return hardware != null ? hardware : software;
        }

        return this.softwareVideoDecoderFactory.createDecoder(codecInfo);
    }

    @Override
    public VideoCodecInfo[] getSupportedCodecs() {
        List<VideoCodecInfo> codecs = new ArrayList<>();

        VideoCodecInfo h264Baseline = null;
        VideoCodecInfo h264High = null;

        VideoCodecInfo[] hwCodecs = this.hardwareVideoDecoderFactory.getSupportedCodecs();
        for (VideoCodecInfo hwCodec : hwCodecs) {
            if (hwCodec.name.equalsIgnoreCase("H264")) {
                String profileLevel = hwCodec.params.get(VideoCodecInfo.H264_FMTP_PROFILE_LEVEL_ID);
                if (profileLevel == null) {
                    continue;
                }
                if (profileLevel.equalsIgnoreCase(VideoCodecInfo.H264_CONSTRAINED_HIGH_3_1)) {
                    h264High = hwCodec;
                } else if (profileLevel.equalsIgnoreCase(VideoCodecInfo.H264_CONSTRAINED_BASELINE_3_1)) {
                    h264Baseline = hwCodec;
                }
            }
        }

        if (h264High != null) {
            codecs.add(h264High);
        }
        if (h264Baseline != null) {
            codecs.add(h264Baseline);
        }
        codecs.addAll(Arrays.asList(this.softwareVideoDecoderFactory.getSupportedCodecs()));

        return codecs.toArray(new VideoCodecInfo[codecs.size()]);
    }
}
