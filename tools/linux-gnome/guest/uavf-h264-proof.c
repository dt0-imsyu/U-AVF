// SPDX-License-Identifier: MIT
// Copyright (c) U-AVF contributors
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <x264.h>

enum { WIDTH = 128, HEIGHT = 128 };

static void put_le(uint8_t *field, uint64_t value, size_t bytes)
{
    for (size_t i = 0; i < bytes; ++i)
        field[i] = (uint8_t)(value >> (8 * i));
}

static int write_frame(x264_t *encoder, x264_picture_t *picture, unsigned sequence)
{
    for (int row = 0; row < HEIGHT; ++row) {
        uint8_t *luma = picture->img.plane[0] + row * picture->img.i_stride[0];
        memset(luma, sequence == 1 ? 40 : 200, WIDTH / 2);
        memset(luma + WIDTH / 2, sequence == 1 ? 200 : 40, WIDTH / 2);
    }
    picture->i_pts = sequence - 1;
    picture->i_type = X264_TYPE_IDR;
    x264_picture_t encoded;
    x264_nal_t *units;
    int count;
    int bytes = x264_encoder_encode(encoder, &units, &count, picture, &encoded);
    if (bytes <= 0 || count <= 0 || !encoded.b_keyframe || encoded.i_pts != picture->i_pts)
        return 0;

    uint8_t header[40] = {'U', 'V', 'F', '1', 1, 0, 2, 0, 1};
    put_le(header + 12, 1, 4);
    put_le(header + 16, sequence, 4);
    put_le(header + 20, WIDTH, 2);
    put_le(header + 22, HEIGHT, 2);
    put_le(header + 24, (uint64_t)sequence * 33333, 8);
    put_le(header + 32, (uint64_t)bytes, 4);
    return fwrite(header, 1, sizeof(header), stdout) == sizeof(header)
        && fwrite(units[0].p_payload, 1, (size_t)bytes, stdout) == (size_t)bytes;
}

int main(void)
{
    x264_param_t params;
    if (x264_param_default_preset(&params, "ultrafast", "zerolatency") < 0)
        return 1;
    params.i_width = WIDTH;
    params.i_height = HEIGHT;
    params.i_csp = X264_CSP_I420;
    params.i_threads = 1;
    params.i_fps_num = 30;
    params.i_fps_den = 1;
    params.i_log_level = X264_LOG_ERROR;
    params.b_annexb = 1;
    params.b_repeat_headers = 1;
    if (x264_param_apply_profile(&params, "baseline") < 0)
        return 1;
    x264_t *encoder = x264_encoder_open(&params);
    if (!encoder)
        return 1;
    x264_picture_t picture;
    int ok = x264_picture_alloc(&picture, X264_CSP_I420, WIDTH, HEIGHT) == 0;
    if (ok) {
        for (int plane = 1; plane <= 2; ++plane)
            for (int row = 0; row < HEIGHT / 2; ++row)
                memset(picture.img.plane[plane] + row * picture.img.i_stride[plane], 128, WIDTH / 2);
        ok = write_frame(encoder, &picture, 1) && write_frame(encoder, &picture, 2)
            && fflush(stdout) == 0;
        x264_picture_clean(&picture);
    }
    x264_encoder_close(encoder);
    return ok ? 0 : 1;
}
