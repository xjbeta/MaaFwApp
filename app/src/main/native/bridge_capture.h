#ifndef BRIDGE_CAPTURE_H
#define BRIDGE_CAPTURE_H

#include "bridge_internal.h"

#include <media/NdkImage.h>

#include <memory>
#include <string>

using ImagePtr = std::shared_ptr<AImage>;

jobject SetupNativeCapturer(JNIEnv *env, int width, int height);
void ReleaseNativeCapturer();

// 把当前最新 AImage 转成 BGR 帧缓冲；同一帧已转换过会直接跳过
bool EnsureLatestFrameConverted();

// 换黑帧后丢掉同一帧的待转换图，避免下次取图又把残影转回来
void DiscardPendingCaptureFrame(int64_t expectedFrameCount);

// 采集收尾停在哪一步，没在收尾返回空串；卡死诊断用，不加锁
std::string DescribeReleaseStage();

#endif // BRIDGE_CAPTURE_H
