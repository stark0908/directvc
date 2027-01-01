// Encodes a moving picture on the video chip, changes the data rate on the way, decodes it and compares.
#include "video_chip.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

static int failures = 0;
static void expect(bool good, const char *what)
{
    if (!good) {
        printf("  FAILED: %s\n", what);
        failures++;
    }
}

struct Picture {
    int w, h;
    std::vector<uint8_t> y, u, v;
    Picture(int w, int h, int n) : w(w), h(h), y(size_t(w * h)), u(size_t(w * h / 4)), v(size_t(w * h / 4))
    {
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++) {
                const int x = i + n * 4;
                y[size_t(j * w + i)] = uint8_t(110 + 50 * std::sin(x / 37.0) * std::cos(j / 29.0) + 25 * ((x / 64 + j / 64) & 1));
            }
        for (int j = 0; j < h / 2; j++) {
            memset(&u[size_t(j * w / 2)], 90 + j * 70 / h, size_t(w / 2));
            memset(&v[size_t(j * w / 2)], 150 - j * 60 / h, size_t(w / 2));
        }
    }
    picture_view view() const { return {w, h, 0, 0, 0, y.data(), u.data(), v.data(), w, w / 2, w / 2}; }
};

static double quality(const Picture &a, const picture_view &b)
{
    double sum = 0;
    for (int j = 0; j < a.h; j++)
        for (int i = 0; i < a.w; i++) {
            const int d = a.y[size_t(j * a.w + i)] - b.y[j * b.y_stride + i];
            sum += d * d;
        }
    for (int j = 0; j < a.h / 2; j++)
        for (int i = 0; i < a.w / 2; i++) {
            const int d = a.u[size_t(j * a.w / 2 + i)] - (b.v ? b.u[j * b.u_stride + i] : b.u[j * b.u_stride + 2 * i]);
            sum += d * d;
        }
    return sum == 0 ? 99 : 10 * std::log10(255.0 * 255 * a.w * a.h * 1.25 / sum);
}

static void run(int h265, int w, int h, FILE *dump)
{
    printf("%s %dx%d\n", h265 ? "H.265" : "H.264", w, h);
    const hw_codecs &chip = *videoChip();
    void *encoder = chip.encoder_open(h265, w, h, 30, 3000000), *decoder = chip.decoder_open(h265);
    expect(encoder && decoder, "opens");
    if (!encoder || !decoder)
        return;
    const int rates[] = {3000000, 1000000, 300000, 4000000};
    double encodeMs = 0, decodeMs = 0;
    int pictures = 0;
    std::vector<Picture> all;
    for (int n = 0; n < 32; n++)
        all.emplace_back(w, h, n);
    for (const int rate : rates) {
        chip.encoder_rate(encoder, 30, rate);
        long total = 0;
        double worst = 99;
        int keys = 0, largest = 0;
        for (int n = 0; n < 90; n++, pictures++) {
            const Picture &in = all[size_t(pictures % 62 < 32 ? pictures % 62 : 62 - pictures % 62)]; // forth and back
            const auto view = in.view();
            int key = rate == 1000000 && n == 45; // asked for in the middle
            const bool asked = key;
            const uint8_t *data;
            const auto t0 = std::chrono::steady_clock::now();
            const int size = chip.encoder_encode(encoder, &view, &key, &data);
            const auto t1 = std::chrono::steady_clock::now();
            picture_view out{};
            expect(size > 0, "encodes");
            if (size <= 0)
                return;
            if (dump)
                fwrite(data, 1, size_t(size), dump);
            const int got = chip.decoder_decode(decoder, data, size, &out);
            const auto t2 = std::chrono::steady_clock::now();
            expect(got == 1 && out.width == w && out.height == h, "each picture comes out at once, in its size");
            expect(!!key == (pictures == 0 || asked), "key pictures only at the start and when asked for");
            if (got != 1)
                return;
            encodeMs += std::chrono::duration<double, std::milli>(t1 - t0).count();
            decodeMs += std::chrono::duration<double, std::milli>(t2 - t1).count();
            worst = std::min(worst, quality(in, out));
            keys += key;
            largest = std::max(largest, size);
            if (n >= 30)
                total += size;
        }
        const double real = double(total) * 8 / 2;
        printf("  asked %4d kbit/s: %4.0f kbit/s, largest picture %3d kB, worst quality %.1f dB, %d key\n", rate / 1000, real / 1000, largest / 1000, worst, keys);
        expect(real < rate * 1.15, "stays within the data rate");
        expect(worst > (rate >= 1000000 ? 30 : 24), "looks right");
    }
    printf("  %.1f ms to encode, %.1f ms to decode\n", encodeMs / pictures, decodeMs / pictures);
    chip.encoder_close(encoder);
    chip.decoder_close(decoder);
}

int main(int argc, char **argv)
{
    for (const int h265 : {1, 0}) {
        if (!videoChip()->can_encode(h265)) {
            printf("This computer's video chip cannot encode %s; skipped.\n", h265 ? "H.265" : "H.264");
            continue;
        }
        FILE *dump = argc > 1 ? fopen((std::string(argv[1]) + (h265 ? "/out.h265" : "/out.h264")).c_str(), "wb") : nullptr;
        run(h265, 1920, 1080, dump);
        if (dump)
            fclose(dump);
        run(h265, 1280, 720, nullptr);
        run(h265, 638, 358, nullptr);
    }
    return failures != 0;
}
