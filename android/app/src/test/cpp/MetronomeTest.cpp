#include "Metronome.h"
#include <cassert>
#include <cstdio>
#include <vector>
using splislices::Metronome;

int main() {
    for (const double tempo : {.5, .73, 1., 1.37, 1.5}) {
        for (int subdivision = 1; subdivision <= 3; subdivision++) {
            Metronome metro;
            metro.setBeats({0, 4800, 9600});
            metro.configure(true, 1.f, subdivision);
            metro.submit(0, 14400, tempo);
            std::vector<float> output(static_cast<int>(14400 / tempo));
            metro.mix(output.data(), static_cast<int>(output.size()), 1, 48000);
            std::vector<int> starts;
            for (int i = 1; i < static_cast<int>(output.size()); ++i) {
                if (output[i] != 0 && output[i - 1] == 0) starts.push_back(i);
            }
            std::vector<int> beats = subdivision == 1 ? std::vector<int>{0, 9600} :
                subdivision == 2 ? std::vector<int>{0, 4800, 9600} : std::vector<int>{0, 2400, 4800, 7200, 9600};
            assert(starts.size() == beats.size());
            for (size_t i = 0; i < beats.size(); ++i) {
                const int error = std::abs(starts[i] - 1 - static_cast<int>(std::ceil(beats[i] / tempo - 1e-8)));
                assert(error <= 1);
            }
        }
    }
    Metronome metro;
    metro.setBeats({0, 2400, 4800, 7200});
    metro.configure(true, 1.f, 2);
    metro.submit(0, 4800, 1.);
    metro.submit(0, 4800, 1.);
    std::vector<float> loop(9600);
    metro.mix(loop.data(), static_cast<int>(loop.size()), 1, 48000);
    for (int n : {1, 2401, 4801, 7201}) assert(loop[n] != 0.f);
    metro.clear();
    metro.submit(4800, 2400, 1.);
    float afterSeek[2]{};
    metro.mix(afterSeek, 2, 1, 48000);
    assert(afterSeek[1] != 0.f);
    std::puts("15 tempo/subdivision combinations passed (<= 1 frame mapping error); loop and seek passed");
}
