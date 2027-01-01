#pragma once
#include "api/audio/audio_device.h"
#include "api/scoped_refptr.h"

/** For tests: a microphone with made-up speech, and a loudspeaker that reports once a second how loud it would be. */
webrtc::scoped_refptr<webrtc::AudioDeviceModule> createFakeSound();
