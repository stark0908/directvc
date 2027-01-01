package com.directvc.media

import org.webrtc.RtpParameters

// Under load both keep their size and drop frames instead.
val VideoConfig.CAMERA_DEGRADATION_PREFERENCE get() = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
val ScreenShareConfig.DEGRADATION_PREFERENCE get() = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
