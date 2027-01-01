package com.directvc.media

object CodecConstants {
    const val H265_MIME = "video/hevc"
    const val H264_MIME = "video/avc"

    const val CODEC_NAME_H265 = "H265"
    const val CODEC_NAME_HEVC = "HEVC"
    const val CODEC_NAME_H264 = "H264"

    // Qualcomm Adreno VPU hardware codec names (Snapdragon 8 Gen 2 / Gen 3)
    const val QTI_HEVC_ENCODER = "c2.qti.hevc.encoder"
    const val QTI_HEVC_DECODER = "c2.qti.hevc.decoder"
    const val QTI_AVC_ENCODER = "c2.qti.avc.encoder"
    const val QTI_AVC_DECODER = "c2.qti.avc.decoder"

    // Legacy Qualcomm OMX names
    const val OMX_QCOM_HEVC_ENCODER = "OMX.qcom.video.encoder.hevc"
    const val OMX_QCOM_HEVC_DECODER = "OMX.qcom.video.decoder.hevc"
    const val OMX_QCOM_AVC_ENCODER = "OMX.qcom.video.encoder.avc"
    const val OMX_QCOM_AVC_DECODER = "OMX.qcom.video.decoder.avc"

    // Android MediaFormat low-latency and priority keys
    const val KEY_LOW_LATENCY = "low-latency"
    const val KEY_PRIORITY = "priority"
    const val PRIORITY_REALTIME = 0
}
