#ifndef DROIDDECK_HUDLINE_H
#define DROIDDECK_HUDLINE_H

#include <stdint.h>

struct hud_stroke {
    float width;
    uint32_t argb;
};

/*
 * Draws strokes with round joins and ends along the same line, the first one lowest, over premultiplied RGBA pixels.
 * stride counts pixels, points holds count pairs of x and y along a line that never turns back, squares has room for
 * width * height values, and there are at most two strokes.
 */
void hud_line_draw(uint8_t *pixels, int stride, int width, int height, float *squares, const float *points, int count,
                   const struct hud_stroke *strokes, int stroke_count);

#endif
