import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SOURCES = Path(__file__).resolve().parents[2] / "app/src/main/cpp/waylandcomp/src"
PROGRAM = r"""
#include <stdio.h>
#include "hudline.h"

enum { W = 24, H = 16, STRIDE = 30 };

int main(void) {
    static uint8_t pixels[STRIDE * H * 4];
    static float squares[W * H];
    for (int i = 0; i < STRIDE * H; i++) pixels[i * 4 + 3] = 128;
    const float points[] = {-50, 8, 6, 8, 12, 8, 12, 8, 90, 8, 1e9f, -1e9f};
    const struct hud_stroke strokes[] = {{8, 0x38FF8000u}, {2, 0xFFFF8000u}};
    hud_line_draw(pixels, STRIDE, W, H, squares, points, 5, strokes, 2);
    for (int y = 0; y < H; y++) printf("%d %d %d %d ", pixels[(y * STRIDE + 9) * 4], pixels[(y * STRIDE + 9) * 4 + 1],
                                       pixels[(y * STRIDE + 9) * 4 + 2], pixels[(y * STRIDE + 9) * 4 + 3]);
    for (int y = 0; y < H; y++)
        for (int x = W; x < STRIDE; x++) if (pixels[(y * STRIDE + x) * 4]) return 2;
    hud_line_draw(pixels, STRIDE, W, H, squares, points, 6, strokes, 2);

    /* Every quarter turn gives the same picture, turned. */
    static uint8_t turned[4][W * W * 4];
    const float graph[] = {7, 12, 9, 9, 11, 15, 13, 12, 15, 12};
    for (int turn = 0; turn < 4; turn++) {
        static float all[W * W];
        float line[10];
        for (int i = 0; i < 10; i += 2) {
            float x = graph[i], y = graph[i + 1];
            line[i] = turn == 0 ? x : turn == 1 ? W - y : turn == 2 ? W - x : y;
            line[i + 1] = turn == 0 ? y : turn == 1 ? x : turn == 2 ? W - y : W - x;
        }
        hud_line_draw(turned[turn], W, W, W, all, line, 5, strokes, 2);
    }
    for (int y = 0; y < W; y++)
        for (int x = 0; x < W; x++) {
            int at[] = {y * W + x, x * W + W - 1 - y, (W - 1 - y) * W + W - 1 - x, (W - 1 - x) * W + y};
            for (int turn = 1; turn < 4; turn++)
                for (int c = 0; c < 4; c++) {
                    int off = turned[turn][at[turn] * 4 + c] - turned[0][at[0] * 4 + c];
                    if (off < -1 || off > 1) return 2 + turn;
                }
        }
    if (!turned[0][(12 * W + 4) * 4 + 3]) return 6;
    return 0;
}
"""


@unittest.skipUnless(shutil.which("cc"), "needs a C compiler")
class HudLineTest(unittest.TestCase):
    def test_line_covers_its_width_over_a_glow_and_stays_inside(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp, "line.c")
            source.write_text(PROGRAM)
            subprocess.run(["cc", "-g", "-fsanitize=address,undefined", "-fno-sanitize-recover=all", f"-I{SOURCES}", str(source),
                            str(SOURCES / "hudline.c"), "-lm", "-o", f"{tmp}/line"], check=True)
            out = subprocess.run([f"{tmp}/line"], check=True, capture_output=True, text=True).stdout.split()
        column = [tuple(int(v) for v in out[i:i + 4]) for i in range(0, len(out), 4)]
        self.assertEqual(column[3], (0, 0, 0, 128))
        self.assertEqual(column[4], (56, 28, 0, 156))
        self.assertEqual(column[7], (255, 128, 0, 255))
        self.assertEqual(column, column[::-1])


if __name__ == "__main__":
    unittest.main()
