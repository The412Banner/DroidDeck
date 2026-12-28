#include "hudline.h"

#include <math.h>
#include <stddef.h>
#include <string.h>

/* The alpha that a stroke has at a distance from the middle of its line. */
static uint32_t alpha_at(const struct hud_stroke *stroke, float distance) {
    float cover = stroke->width * 0.5f + 0.5f - distance;
    if (cover > stroke->width) cover = stroke->width;
    if (cover > 1.0f) cover = 1.0f;
    return cover > 0.0f ? (uint32_t)(cover * (float)(stroke->argb >> 24) + 0.5f) : 0;
}

/* Two channels at once, rounded like a division by 255. */
static uint32_t over(uint32_t below, uint32_t colour, uint32_t alpha) {
    uint32_t sum = colour * alpha + below * (255 - alpha) + 0x800080u;
    return ((sum + ((sum >> 8) & 0xFF00FFu)) >> 8) & 0xFF00FFu;
}

static void blend(uint8_t *at, uint32_t argb, uint32_t alpha) {
    uint32_t pixel;
    memcpy(&pixel, at, 4);
    uint32_t red_blue = over(pixel & 0xFF00FFu, ((argb >> 16) & 0xFFu) | ((argb & 0xFFu) << 16), alpha);
    uint32_t green_alpha = over((pixel >> 8) & 0xFF00FFu, ((argb >> 8) & 0xFFu) | 0xFF0000u, alpha);
    pixel = red_blue | (green_alpha << 8);
    memcpy(at, &pixel, 4);
}

static int within(float value, int most) {
    return value <= 0.0f ? 0 : value >= (float)most ? most : (int)value;
}

void hud_line_draw(uint8_t *pixels, int stride, int width, int height, float *squares, const float *points, int count,
                   const struct hud_stroke *strokes, int stroke_count) {
    /* u runs along the graph and v across it, also in a buffer that is turned sideways. */
    int along = fabsf(points[2 * count - 2] - points[0]) >= fabsf(points[2 * count - 1] - points[1]) ? 0 : 1;
    int length = along ? height : width, breadth = along ? width : height;
    ptrdiff_t next_u = along ? (ptrdiff_t)stride * 4 : 4, next_v = along ? 4 : (ptrdiff_t)stride * 4;

    float reach = 0.0f, low = INFINITY, high = -INFINITY;
    for (int s = 0; s < stroke_count; s++) reach = fmaxf(reach, strokes[s].width * 0.5f + 0.5f);
    for (int i = 0; i < count; i++) {
        low = fminf(low, points[2 * i + 1 - along]);
        high = fmaxf(high, points[2 * i + 1 - along]);
    }
    int first = within(low - reach, breadth), last = within(high + reach + 1.0f, breadth), band = last - first;
    if (band <= 0) return;
    float far = reach * reach;
    for (int i = 0; i < length * band; i++) squares[i] = far;

    for (int i = 0; i + 1 < count; i++) {
        float au = points[2 * i + along], av = points[2 * i + 1 - along];
        float du = points[2 * i + 2 + along] - au, dv = points[2 * i + 3 - along] - av;
        float square = du * du + dv * dv;
        float part = square > 0.0f ? 1.0f / square : 0.0f;
        /* The line never turns back, so past its ends a segment is only the nearest one as far as it leans. */
        float lean = i == 0 || i + 2 == count ? reach : square > 0.0f ? reach * fabsf(dv) * sqrtf(part) : 0.0f;
        int left = within(fminf(au, au + du) - lean - 0.5f, length);
        int right = within(fmaxf(au, au + du) + lean + 1.5f, length);
        int top = within(fminf(av, av + dv) - reach - (float)first, band);
        int bottom = within(fmaxf(av, av + dv) + reach + 1.0f - (float)first, band);
        float start = (float)first + 0.5f - av;
        for (int u = left; u < right; u++) {
            float *column = squares + (size_t)u * band;
            float pu = (float)u + 0.5f - au;
            for (int v = top; v < bottom; v++) {
                float pv = (float)v + start;
                float t = (pu * du + pv * dv) * part;
                t = t < 0.0f ? 0.0f : t;
                t = t > 1.0f ? 1.0f : t;
                float eu = pu - t * du, ev = pv - t * dv;
                float distance = eu * eu + ev * ev;
                column[v] = distance < column[v] ? distance : column[v];
            }
        }
    }

    for (int u = 0; u < length; u++) {
        const float *column = squares + (size_t)u * band;
        uint8_t *at = pixels + u * next_u + first * next_v;
        for (int v = 0; v < band; v++, at += next_v) {
            if (column[v] >= far) continue;
            float distance = sqrtf(column[v]);
            uint32_t alphas[2] = {0, 0};
            int lowest = stroke_count - 1;
            for (int s = lowest; s >= 0; s--) {
                alphas[s] = alpha_at(&strokes[s], distance);
                lowest = s;
                if (alphas[s] == 255) break;
            }
            for (int s = lowest; s < stroke_count; s++) if (alphas[s]) blend(at, strokes[s].argb, alphas[s]);
        }
    }
}
