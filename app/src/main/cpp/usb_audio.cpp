// USB host output. Only the playback thread owns the handle; the worker alone
// submits and reaps requests. Android owns the fd and the interface claims.
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <poll.h>
#include <algorithm>
#include <atomic>
#include <cstring>
#include <condition_variable>
#include <chrono>
#include <mutex>
#include <thread>
#include <vector>
#include <cerrno>
#include <cstdlib>

namespace {
struct Transfer {
    usbdevfs_urb* urb = nullptr;
    std::vector<uint8_t> bytes;
    int frames = 0;
    bool pending = false;
    void init(int ep, int count, int capacity) {
        bytes.resize(count * capacity);
        urb = static_cast<usbdevfs_urb*>(calloc(1, sizeof(usbdevfs_urb) + count * sizeof(usbdevfs_iso_packet_desc)));
        urb->endpoint = ep;
        urb->type = USBDEVFS_URB_TYPE_ISO;
        urb->flags = USBDEVFS_URB_ISO_ASAP;
        urb->buffer = bytes.data();
        urb->number_of_packets = count;
        urb->usercontext = this;
    }
    ~Transfer() { free(urb); }
};

struct Stream {
    int fd, rate, width, slot, capacity, packetsPerSecond;
    bool dop, nativeDsd;
    std::vector<uint8_t> ring;
    std::mutex lock;
    std::condition_variable wake;
    int read = 0, queued = 0;
    std::atomic<int64_t> played{0};
    std::atomic<int> error{0};
    std::atomic<bool> running{false}, quit{false};
    std::thread worker;
    Transfer transfers[16];
    int captureWidth = 0;
    std::atomic<int> underruns{0}, feedbackHz{0};
    int elapsedPackets = 0, observedPackets = 0, observedFrames = 0;
    bool starving = false;
    std::atomic<bool> ending{false};
    int pending = 0;
    uint64_t phase = 0, step = 0;
    uint8_t marker = 5;

    Stream(int fd, int rate, int width, int slot, int capacity, int pps, bool dop, bool nativeDsd = false)
        : fd(fd), rate(rate), width(width), slot(slot), capacity(capacity),
          packetsPerSecond(pps), dop(dop), nativeDsd(nativeDsd), ring(rate / 4 * width * 2) {
        step = (uint64_t(rate) << 32) / pps;
    }

    int push(const uint8_t* data, int size) {
        if (error) return -error.load();
        std::lock_guard<std::mutex> guard(lock);
        int n = std::min(size, int(ring.size()) - queued);
        int pos = (read + queued) % ring.size();
        int first = std::min(n, int(ring.size()) - pos);
        memcpy(ring.data() + pos, data, first);
        memcpy(ring.data(), data + first, n - first);
        queued += n;
        wake.notify_one();
        return n;
    }

    void fill(Transfer& t) {
        auto* urb = t.urb;
        t.frames = 0;
        urb->buffer_length = 0;
        std::lock_guard<std::mutex> guard(lock);
        elapsedPackets = std::min(packetsPerSecond, elapsedPackets + urb->number_of_packets);
        if (elapsedPackets >= packetsPerSecond / 2) {
            feedbackHz = 0;
            step = (uint64_t(rate) << 32) / packetsPerSecond;
        }
        for (int i = 0; i < urb->number_of_packets; ++i) {
            phase += step;
            int frames = std::min(int(phase >> 32), capacity / (slot * 2));
            phase &= 0xffffffff;
            urb->iso_frame_desc[i].length = frames * slot * 2;
            auto* out = t.bytes.data() + urb->buffer_length;
            urb->buffer_length += frames * slot * 2;
            for (int f = 0; f < frames; ++f) {
                bool data = queued >= width * 2 && running;
                for (int c = 0; c < 2; ++c) {
                    for (int b = 0; b < slot - width - int(dop); ++b) *out++ = 0;
                    for (int b = 0; b < width; ++b) {
                        *out++ = data ? ring[read++] : (dop || nativeDsd ? 0x69 : 0);
                    }
                    if (dop) *out++ = marker;
                }
                if (!data && !starving && running && !ending) ++underruns;
                starving = !data;
                if (data) {
                    if (read == int(ring.size())) read = 0;
                    queued -= width * 2;
                    ++t.frames;
                }
                marker ^= 0xff;
            }
        }
    }

    bool submit(Transfer& t) {
        auto* u = t.urb;
        u->status = u->error_count = u->actual_length = 0;
        if (ioctl(fd, USBDEVFS_SUBMITURB, u) < 0) {
            error = errno;
            return false;
        }
        t.pending = true;
        ++pending;
        return true;
    }

    void feedback(Transfer& t) {
        if (captureWidth) {
            // Only packet lengths are used. Never retain or forward capture audio.
            for (int i = 0; i < t.urb->number_of_packets; ++i) {
                auto packet = t.urb->iso_frame_desc[i];
                int frames = packet.actual_length / captureWidth;
                if (!packet.actual_length || packet.actual_length % captureWidth ||
                    std::abs(frames - rate / packetsPerSecond) > 2) {
                    observedFrames = observedPackets = 0;
                    continue;
                }
                observedFrames += frames;
                if (++observedPackets >= std::max(16, packetsPerSecond / 20)) {
                    int hz = observedFrames * packetsPerSecond / observedPackets;
                    if (std::abs(hz - rate) <= rate / 50) {
                        step = (uint64_t(observedFrames) << 32) / observedPackets;
                        feedbackHz = hz;
                        elapsedPackets = 0;
                    }
                    observedPackets = observedFrames = 0;
                }
            }
            memset(t.bytes.data(), 0, t.bytes.size());
            return;
        }
        int n = t.urb->iso_frame_desc[0].actual_length;
        if ((n != 3 && n != 4) || n > int(t.bytes.size())) return;
        uint32_t value = 0;
        memcpy(&value, t.bytes.data(), n);
        // Full speed uses 10.14 frames/ms; high speed uses 16.16 frames/microframe.
        uint64_t next = (uint64_t(value) << (n == 3 ? 18 : 16)) * (n == 3 ? 1000 : 8000) / packetsPerSecond;
        uint64_t nominal = (uint64_t(rate) << 32) / packetsPerSecond;
        // Some high-speed firmware reports frames/ms instead of frames/microframe.
        // Accept a power-of-two correction only inside the nominal tolerance.
        if (!next) return;
        for (int i = 0; i < 3 && next > nominal * 102 / 100; ++i) next >>= 1;
        for (int i = 0; i < 3 && next < nominal * 98 / 100; ++i) next <<= 1;
        if (next > nominal * 98 / 100 && next < nominal * 102 / 100) {
            step = next;
            feedbackHz = int((step * packetsPerSecond) >> 32);
            elapsedPackets = 0;
        }
    }

    void loop() {
        setpriority(PRIO_PROCESS, 0, -16);
        bool active = false;
        bool draining = false;
        while (!quit && !error) {
            if (!running) draining = true;
            if (draining && !pending) {
                active = false;
                draining = false;
            }
            if (!active) {
                {
                    // Prime the USB queue before starting. A short final buffer
                    // must also drain when there is no more input to come.
                    std::unique_lock<std::mutex> guard(lock);
                    wake.wait(guard, [&] { return quit || (running && queued > 0); });
                    wake.wait_for(guard, std::chrono::milliseconds(30), [&] {
                        return quit || !running || queued >= rate / 40 * width * 2;
                    });
                    if (quit || !running) continue;
                }
                active = true;
                for (auto& t : transfers) {
                    if (!t.urb) continue;
                    if (&t < &transfers[8]) fill(t);
                    if (!submit(t)) break;
                }
                if (error) break;
            }
            pollfd p{fd, POLLOUT, 0};
            int result = poll(&p, 1, 20);
            if (result < 0 && errno == EINTR) continue;
            if (result < 0 || (p.revents & (POLLERR | POLLHUP | POLLNVAL))) { error = ENODEV; break; }
            if (!result) continue;
            usbdevfs_urb* done = nullptr;
            if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &done) < 0) {
                if (errno == EAGAIN || errno == EINTR) continue;
                error = errno;
                break;
            }
            auto& t = *static_cast<Transfer*>(done->usercontext);
            t.pending = false;
            --pending;
            if (done->status || done->error_count) { error = EIO; break; }
            if (&t < &transfers[8]) played += t.frames;
            if (draining) continue;
            if (&t >= &transfers[8]) feedback(t);
            else fill(t);
            if (!submit(t)) break;
        }
        for (auto& t : transfers) if (t.pending) ioctl(fd, USBDEVFS_DISCARDURB, t.urb);
        while (pending > 0) {
            void* done = nullptr;
            if (ioctl(fd, USBDEVFS_REAPURB, &done) == 0) --pending;
            else if (errno != EINTR) break;
        }
    }
    void setPlaying(bool value) {
        std::lock_guard<std::mutex> guard(lock);
        running = value;
        wake.notify_one();
    }

    ~Stream() {
        quit = true;
        setPlaying(false);
        if (worker.joinable()) worker.join();
    }
};
}

#define USB_METHOD(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_hippo_ehviewer_ui_music_UsbIso_##name
USB_METHOD(jint, speed)(JNIEnv*, jobject, jint fd) {
    return ioctl(fd, USBDEVFS_GET_SPEED);
}
USB_METHOD(jint, reattach)(JNIEnv*, jobject, jint fd, jint iface) {
    usbdevfs_ioctl cmd{};
    cmd.ifno = iface;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    return ioctl(fd, USBDEVFS_IOCTL, &cmd);
}
USB_METHOD(jlong, start)(JNIEnv*, jobject, jint fd, jint rate, jint width, jint slot, jint ep,
                         jint capacity, jint pps, jint fb, jint fbSize, jint captureWidth, jboolean dop, jboolean nativeDsd) {
    if (nativeDsd && (dop || width != 4 || slot != 4)) return 0;
    if (rate < 8000 || rate > 768000 || width < 2 || slot > 4 || width + int(dop) > slot ||
        pps < 125 || pps > 8000 || capacity > 1024 || capacity < ((rate + pps - 1) / pps) * slot * 2 ||
        (captureWidth && (!fb || captureWidth < 4 || captureWidth > 8 || fbSize > 1024 ||
                         fbSize < ((rate + pps - 1) / pps) * captureWidth)) ||
        (fb && !captureWidth && fbSize != 3 && fbSize != 4)) return 0;
    auto* s = new Stream(fd, rate, width, slot, capacity, pps, dop, nativeDsd);
    for (int i = 0; i < 8; ++i) s->transfers[i].init(ep, std::max(1, pps / 500), capacity);
    if (captureWidth) {
        s->captureWidth = captureWidth;
        for (int i = 8; i < 16; ++i) {
            auto& t = s->transfers[i];
            int count = std::max(1, pps / 500);
            t.init(fb, count, fbSize);
            t.urb->buffer_length = count * fbSize;
            for (int j = 0; j < count; ++j) t.urb->iso_frame_desc[j].length = fbSize;
        }
    } else if (fb) {
        auto& t = s->transfers[8];
        t.init(fb, 1, fbSize);
        t.urb->buffer_length = fbSize;
        t.urb->iso_frame_desc[0].length = fbSize;
    }
    s->worker = std::thread([s] { s->loop(); });
    return reinterpret_cast<jlong>(s);
}
USB_METHOD(jint, write)(JNIEnv* env, jobject, jlong ptr, jobject buffer, jint offset, jint size) {
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    auto* s = reinterpret_cast<Stream*>(ptr);
    if (!data || offset < 0 || size < 0 || size % (s->width * 2) ||
        jlong(offset) + size > env->GetDirectBufferCapacity(buffer)) return -EINVAL;
    return s->push(data + offset, size);
}
USB_METHOD(jlong, position)(JNIEnv*, jobject, jlong ptr) {
    auto* s = reinterpret_cast<Stream*>(ptr);
    return s->error ? -s->error.load() : s->played.load();
}
USB_METHOD(jlong, stats)(JNIEnv*, jobject, jlong ptr) {
    auto* s = reinterpret_cast<Stream*>(ptr);
    return (jlong(s->underruns.load()) << 32) | s->feedbackHz.load();
}
USB_METHOD(void, drain)(JNIEnv*, jobject, jlong ptr) {
    reinterpret_cast<Stream*>(ptr)->ending = true;
}
USB_METHOD(void, play)(JNIEnv*, jobject, jlong ptr, jboolean value) {
    reinterpret_cast<Stream*>(ptr)->setPlaying(value);
}
USB_METHOD(void, close)(JNIEnv*, jobject, jlong ptr) {
    delete reinterpret_cast<Stream*>(ptr);
}
