#pragma once
#include <functional>
#include <memory>

#include "api/video_codecs/video_decoder_factory.h"
#include "api/video_codecs/video_encoder_factory.h"
#include "hw_codecs.h"

/** H.265 first and H.264 as the fallback, as on the phone. [lost] is called when one fails for good. */
std::unique_ptr<webrtc::VideoEncoderFactory> createEncoders(const hw_codecs *chip, std::function<void()> lost);
std::unique_ptr<webrtc::VideoDecoderFactory> createDecoders(const hw_codecs *chip, std::function<void()> lost);
