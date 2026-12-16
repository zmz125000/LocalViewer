// Host regression test. Build with a C++17 compiler and JDK JNI includes.
#include "../../main/cpp/usb_audio.cpp"
#include <cassert>

int main() {
    {
        Stream s(-1, 48000, 2, 4, 512, 8000, false);
        auto& fb = s.transfers[8];
        fb.init(0x81, 1, 4);
        fb.urb->iso_frame_desc[0].actual_length = 4;
        uint32_t value = (6 << 16) + 8;
        memcpy(fb.bytes.data(), &value, 4);
        s.feedback(fb);
        assert(s.step == (uint64_t(value) << 16));
        memset(fb.bytes.data(), 0, 4);
        s.feedback(fb);
        assert(s.step == (uint64_t(value) << 16));
        value = 48 << 16;
        memcpy(fb.bytes.data(), &value, 4);
        s.feedback(fb);
        assert(s.feedbackHz == 48000);
        s.worker = std::thread([&s] { s.loop(); });
    }
    {
        Stream s(-1, 705600, 4, 4, 1024, 8000, false, true);
        auto& t = s.transfers[0];
        t.init(1, 16, 1024);
        s.running = true;
        uint8_t payload[] = {1,2,3,4,5,6,7,8};
        assert(s.push(payload, sizeof(payload)) == 8);
        s.fill(t);
        assert(t.frames == 1);
        assert(memcmp(t.bytes.data(), payload, 8) == 0);
        for (int i = 8; i < 16; ++i) assert(t.bytes[i] == 0x69);
    }
    {
        Stream s(-1, 48000, 2, 4, 512, 8000, false);
        s.captureWidth = 4;
        auto& t = s.transfers[8];
        t.init(0x81, 16, 64);
        memset(t.bytes.data(), 0xab, t.bytes.size());
        for (int i = 0; i < 16; ++i) t.urb->iso_frame_desc[i].actual_length = 24;
        for (int i = 0; i < 25; ++i) s.feedback(t);
        assert(s.feedbackHz == 48000 && s.step == (uint64_t(6) << 32));
        for (auto b : t.bytes) assert(b == 0);
        auto& out = s.transfers[0];
        out.init(1, 16, 512);
        s.running = true;
        for (int i = 0; i < 250; ++i) s.fill(out);
        assert(s.feedbackHz == 0 && s.underruns == 1);
    }
    for (int slot : {3, 4}) {
        Stream s(-1, 176400, 2, slot, 512, 8000, true);
        auto& t = s.transfers[0];
        t.init(1, 16, 512);
        s.running = true;
        uint8_t payload[] = {1,2,3,4,5,6,7,8};
        assert(s.push(payload, sizeof(payload)) == 8);
        s.fill(t);
        assert(t.frames == 2);
        for (int i = 0; i < 6; ++i) {
            auto* sample = t.bytes.data() + i * slot;
            if (slot == 4) assert(sample[0] == 0);
            assert(sample[slot - 3] == (i < 4 ? 2*i+1 : 0x69));
            assert(sample[slot - 2] == (i < 4 ? 2*i+2 : 0x69));
            assert(sample[slot - 1] == (i / 2 % 2 ? 0xfa : 5));
        }
    }
    // Fractional packet sizes must not restart the DoP phase at packet or URB boundaries.
    for (int rate : {176400, 352800, 705600}) {
        for (int slot : {3, 4}) {
            Stream s(-1, rate, 2, slot, 1024, 8000, true);
            s.running = true;
            int frames = 0;
            for (int i = 0; i < 8; ++i) {
                auto& t = s.transfers[i];
                t.init(1, 16, 1024);
                std::vector<uint8_t> input(rate / 125, 0x33);
                s.push(input.data(), input.size());
                s.fill(t);
                for (int pos = 0; pos < t.urb->buffer_length; pos += slot * 2, ++frames) {
                    for (int channel = 0; channel < 2; ++channel) {
                        const auto* sample = t.bytes.data() + pos + channel * slot;
                        assert(sample[slot - 1] == (frames % 2 ? 0xfa : 0x05));
                        assert(sample[slot - 2] == 0x33 || sample[slot - 2] == 0x69);
                    }
                }
            }
            assert(frames == rate * 16 / 1000);
        }
    }
    for (int rate : {44100, 48000, 88200, 96000, 176400, 352800, 705600}) {
        Stream s(-1, rate, 2, 4, 1024, 8000, false);
        auto& t = s.transfers[0];
        t.init(1, 16, 1024);
        s.running = true;
        int frames = 0;
        std::vector<uint8_t> data(rate * 4, 0xac);
        for (int i = 0; i < 500; ++i) {
            s.push(data.data(), rate / 4);
            s.fill(t);
            frames += t.frames;
            assert(t.bytes[0] == 0 && t.bytes[1] == 0 && t.bytes[2] == 0xac && t.bytes[3] == 0xac);
        }
        assert(frames >= rate - 1 && frames <= rate);
    }
}
