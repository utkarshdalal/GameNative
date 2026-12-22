#pragma once

#include <android/hardware_buffer.h>
#include <limits.h>
#include <stdbool.h>
#include <stdint.h>

// HAL_PIXEL_FORMAT_BGRA_8888 isn't named in all NDK versions.
#define HAL_PIXEL_FORMAT_BGRA_8888 5

// CPU drawables use short dimensions/strides and a single 32-bit pixel plane.
// DirectByteBuffer capacity must fit a Java int, even on 64-bit devices.
static inline bool valid_pixel_buffer(const AHardwareBuffer_Desc *desc) {
    return (desc->format == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM ||
            desc->format == HAL_PIXEL_FORMAT_BGRA_8888) &&
           desc->layers == 1 && desc->width > 0 && desc->height > 0 &&
           desc->height <= SHRT_MAX && desc->stride >= desc->width &&
           desc->stride <= SHRT_MAX && (uint64_t)desc->stride * desc->height <= INT_MAX / 4;
}
