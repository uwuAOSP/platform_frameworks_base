/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "UwUBootLogHud"

#include "UwUBootLogHud.h"
#include "UwUBootFont.h"

#include <android/log.h>
#include <cutils/properties.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <log/log_read.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstring>

namespace android {

namespace {

static constexpr const char* kFontPaths[] = {
    "/system/fonts/JetBrainsMono-Regular.ttf",
    "/product/fonts/JetBrainsMono-Regular.ttf",
    "/system/fonts/DroidSansMono.ttf",
};

// Minimal 8x8 ASCII bitmap font (32..126), MSB on the left, used only as fallback.
static const uint8_t kFont8x8[95][8] = {
    {0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00}, // ' '
    {0x18,0x3C,0x3C,0x18,0x18,0x00,0x18,0x00}, // '!'
    {0x6C,0x6C,0x24,0x00,0x00,0x00,0x00,0x00}, // '"'
    {0x6C,0x6C,0xFE,0x6C,0xFE,0x6C,0x6C,0x00}, // '#'
    {0x18,0x3E,0x60,0x3C,0x06,0x7C,0x18,0x00}, // '$'
    {0x00,0xC6,0xCC,0x18,0x30,0x66,0xC6,0x00}, // '%'
    {0x38,0x6C,0x38,0x76,0xDC,0xCC,0x76,0x00}, // '&'
    {0x18,0x18,0x30,0x00,0x00,0x00,0x00,0x00}, // '\''
    {0x0C,0x18,0x30,0x30,0x30,0x18,0x0C,0x00}, // '('
    {0x30,0x18,0x0C,0x0C,0x0C,0x18,0x30,0x00}, // ')'
    {0x00,0x66,0x3C,0xFF,0x3C,0x66,0x00,0x00}, // '*'
    {0x00,0x18,0x18,0x7E,0x18,0x18,0x00,0x00}, // '+'
    {0x00,0x00,0x00,0x00,0x00,0x18,0x18,0x30}, // ','
    {0x00,0x00,0x00,0x7E,0x00,0x00,0x00,0x00}, // '-'
    {0x00,0x00,0x00,0x00,0x00,0x18,0x18,0x00}, // '.'
    {0x06,0x0C,0x18,0x30,0x60,0xC0,0x80,0x00}, // '/'
    {0x7C,0xC6,0xCE,0xDE,0xF6,0xE6,0x7C,0x00}, // '0'
    {0x18,0x38,0x18,0x18,0x18,0x18,0x7E,0x00}, // '1'
    {0x7C,0xC6,0x06,0x1C,0x30,0x66,0xFE,0x00}, // '2'
    {0x7C,0xC6,0x06,0x3C,0x06,0xC6,0x7C,0x00}, // '3'
    {0x1C,0x3C,0x6C,0xCC,0xFE,0x0C,0x1E,0x00}, // '4'
    {0xFE,0xC0,0xFC,0x06,0x06,0xC6,0x7C,0x00}, // '5'
    {0x38,0x60,0xC0,0xFC,0xC6,0xC6,0x7C,0x00}, // '6'
    {0xFE,0xC6,0x0C,0x18,0x30,0x30,0x30,0x00}, // '7'
    {0x7C,0xC6,0xC6,0x7C,0xC6,0xC6,0x7C,0x00}, // '8'
    {0x7C,0xC6,0xC6,0x7E,0x06,0x0C,0x78,0x00}, // '9'
    {0x00,0x18,0x18,0x00,0x00,0x18,0x18,0x00}, // ':'
    {0x00,0x18,0x18,0x00,0x00,0x18,0x18,0x30}, // ';'
    {0x0C,0x18,0x30,0x60,0x30,0x18,0x0C,0x00}, // '<'
    {0x00,0x00,0x7E,0x00,0x00,0x7E,0x00,0x00}, // '='
    {0x30,0x18,0x0C,0x06,0x0C,0x18,0x30,0x00}, // '>'
    {0x7C,0xC6,0x0C,0x18,0x18,0x00,0x18,0x00}, // '?'
    {0x7C,0xC6,0xDE,0xDE,0xDE,0xC0,0x78,0x00}, // '@'
    {0x38,0x6C,0xC6,0xFE,0xC6,0xC6,0xC6,0x00}, // 'A'
    {0xFC,0x66,0x66,0x7C,0x66,0x66,0xFC,0x00}, // 'B'
    {0x3C,0x66,0xC0,0xC0,0xC0,0x66,0x3C,0x00}, // 'C'
    {0xF8,0x6C,0x66,0x66,0x66,0x6C,0xF8,0x00}, // 'D'
    {0xFE,0x62,0x68,0x78,0x68,0x62,0xFE,0x00}, // 'E'
    {0xFE,0x62,0x68,0x78,0x68,0x60,0xF0,0x00}, // 'F'
    {0x3C,0x66,0xC0,0xC0,0xCE,0x66,0x3E,0x00}, // 'G'
    {0xC6,0xC6,0xC6,0xFE,0xC6,0xC6,0xC6,0x00}, // 'H'
    {0x3C,0x18,0x18,0x18,0x18,0x18,0x3C,0x00}, // 'I'
    {0x1E,0x0C,0x0C,0x0C,0xCC,0xCC,0x78,0x00}, // 'J'
    {0xE6,0x66,0x6C,0x78,0x6C,0x66,0xE6,0x00}, // 'K'
    {0xF0,0x60,0x60,0x60,0x62,0x66,0xFE,0x00}, // 'L'
    {0xC6,0xEE,0xFE,0xFE,0xD6,0xC6,0xC6,0x00}, // 'M'
    {0xC6,0xE6,0xF6,0xDE,0xCE,0xC6,0xC6,0x00}, // 'N'
    {0x7C,0xC6,0xC6,0xC6,0xC6,0xC6,0x7C,0x00}, // 'O'
    {0xFC,0x66,0x66,0x7C,0x60,0x60,0xF0,0x00}, // 'P'
    {0x7C,0xC6,0xC6,0xC6,0xD6,0xDE,0x7C,0x06}, // 'Q'
    {0xFC,0x66,0x66,0x7C,0x6C,0x66,0xE6,0x00}, // 'R'
    {0x7C,0xC6,0xE0,0x78,0x0E,0xC6,0x7C,0x00}, // 'S'
    {0x7E,0x5A,0x18,0x18,0x18,0x18,0x3C,0x00}, // 'T'
    {0xC6,0xC6,0xC6,0xC6,0xC6,0xC6,0x7C,0x00}, // 'U'
    {0xC6,0xC6,0xC6,0xC6,0x6C,0x38,0x10,0x00}, // 'V'
    {0xC6,0xC6,0xC6,0xD6,0xFE,0xEE,0xC6,0x00}, // 'W'
    {0xC6,0x6C,0x38,0x38,0x6C,0xC6,0xC6,0x00}, // 'X'
    {0x66,0x66,0x66,0x3C,0x18,0x18,0x3C,0x00}, // 'Y'
    {0xFE,0xC6,0x8C,0x18,0x32,0x66,0xFE,0x00}, // 'Z'
    {0x3C,0x30,0x30,0x30,0x30,0x30,0x3C,0x00}, // '['
    {0xC0,0x60,0x30,0x18,0x0C,0x06,0x02,0x00}, // '\\'
    {0x3C,0x0C,0x0C,0x0C,0x0C,0x0C,0x3C,0x00}, // ']'
    {0x10,0x38,0x6C,0xC6,0x00,0x00,0x00,0x00}, // '^'
    {0x00,0x00,0x00,0x00,0x00,0x00,0x00,0xFF}, // '_'
    {0x30,0x18,0x0C,0x00,0x00,0x00,0x00,0x00}, // '`'
    {0x00,0x00,0x78,0x0C,0x7C,0xCC,0x76,0x00}, // 'a'
    {0xE0,0x60,0x7C,0x66,0x66,0x66,0xDC,0x00}, // 'b'
    {0x00,0x00,0x7C,0xC6,0xC0,0xC6,0x7C,0x00}, // 'c'
    {0x1C,0x0C,0x7C,0xCC,0xCC,0xCC,0x76,0x00}, // 'd'
    {0x00,0x00,0x7C,0xC6,0xFE,0xC0,0x7C,0x00}, // 'e'
    {0x38,0x6C,0x60,0xF0,0x60,0x60,0xF0,0x00}, // 'f'
    {0x00,0x00,0x76,0xCC,0xCC,0x7C,0x0C,0x78}, // 'g'
    {0xE0,0x60,0x6C,0x76,0x66,0x66,0xE6,0x00}, // 'h'
    {0x18,0x00,0x38,0x18,0x18,0x18,0x3C,0x00}, // 'i'
    {0x06,0x00,0x0E,0x06,0x06,0x66,0x66,0x3C}, // 'j'
    {0xE0,0x60,0x66,0x6C,0x78,0x6C,0xE6,0x00}, // 'k'
    {0x38,0x18,0x18,0x18,0x18,0x18,0x3C,0x00}, // 'l'
    {0x00,0x00,0xEC,0xFE,0xD6,0xD6,0xC6,0x00}, // 'm'
    {0x00,0x00,0xDC,0x66,0x66,0x66,0x66,0x00}, // 'n'
    {0x00,0x00,0x7C,0xC6,0xC6,0xC6,0x7C,0x00}, // 'o'
    {0x00,0x00,0xDC,0x66,0x66,0x7C,0x60,0xF0}, // 'p'
    {0x00,0x00,0x76,0xCC,0xCC,0x7C,0x0C,0x1E}, // 'q'
    {0x00,0x00,0xDC,0x76,0x60,0x60,0xF0,0x00}, // 'r'
    {0x00,0x00,0x7C,0xC0,0x7C,0x06,0xFC,0x00}, // 's'
    {0x30,0x30,0x7C,0x30,0x30,0x36,0x1C,0x00}, // 't'
    {0x00,0x00,0xCC,0xCC,0xCC,0xCC,0x76,0x00}, // 'u'
    {0x00,0x00,0xC6,0xC6,0x6C,0x38,0x10,0x00}, // 'v'
    {0x00,0x00,0xC6,0xD6,0xD6,0xFE,0x6C,0x00}, // 'w'
    {0x00,0x00,0xC6,0x6C,0x38,0x6C,0xC6,0x00}, // 'x'
    {0x00,0x00,0xC6,0xC6,0xC6,0x7E,0x06,0x7C}, // 'y'
    {0x00,0x00,0xFE,0x8C,0x18,0x32,0xFE,0x00}, // 'z'
    {0x0E,0x18,0x18,0x70,0x18,0x18,0x0E,0x00}, // '{'
    {0x18,0x18,0x18,0x00,0x18,0x18,0x18,0x00}, // '|'
    {0x70,0x18,0x18,0x0E,0x18,0x18,0x70,0x00}, // '}'
    {0x76,0xDC,0x00,0x00,0x00,0x00,0x00,0x00}, // '~'
};

static const char* kVertShader = R"(
    attribute vec2 aPos;
    attribute vec2 aUv;
    varying vec2 vUv;
    void main() {
        gl_Position = vec4(aPos, 0.0, 1.0);
        vUv = aUv;
    }
)";

static const char* kTexFragShader = R"(
    precision mediump float;
    uniform sampler2D uTex;
    varying vec2 vUv;
    void main() {
        gl_FragColor = texture2D(uTex, vUv);
    }
)";

// M3E Wavy Linear Progress Indicator with uwuAOSP ice-blue gradient and stop indicator.
static const char* kWavyFragShader = R"(
    precision highp float;
    uniform vec2 uRes;
    uniform float uProgress;
    uniform float uPhase;
    uniform float uAmp;
    uniform float uThickness;
    uniform float uWavelength;
    varying vec2 vUv;

    void main() {
        vec2 p = vUv * uRes;
        float halfT = uThickness * 0.5;
        float cy = uRes.y * 0.5;
        float x0 = halfT + 2.0;
        float x1 = uRes.x - halfT - 2.0;
        float barW = max(1.0, x1 - x0);
        float activeEnd = x0 + barW * clamp(uProgress, 0.0, 1.0);
        float gap = uThickness * 1.8;
        float trackStart = activeEnd + gap;
        float stopCx = x1;
        float trackEnd = x1 - uThickness - 8.0;

        vec3 cLeft = vec3(141.0, 227.0, 253.0) / 255.0;
        vec3 cMid  = vec3(155.0, 195.0, 251.0) / 255.0;
        vec3 cRight = vec3(188.0, 219.0, 253.0) / 255.0;
        vec3 cTrack = vec3(52.0, 60.0, 76.0) / 255.0;

        float alpha = 0.0;
        vec3 col = cTrack;

        // 1. Active wavy segment
        if (uProgress > 0.002) {
            float cx = clamp(p.x, x0, activeEnd);
            float freq = 6.2831853 / max(8.0, uWavelength);
            float wy = cy + uAmp * sin((cx - x0) * freq - uPhase);
            float slope = uAmp * freq * cos((cx - x0) * freq - uPhase);
            float dist = (p.x < x0 || p.x > activeEnd)
                ? length(vec2(p.x - cx, p.y - wy))
                : abs(p.y - wy) / sqrt(1.0 + slope * slope);
            float a = smoothstep(halfT + 0.9, halfT - 0.6, dist);
            if (a > alpha) {
                alpha = a;
                float t = clamp((cx - x0) / barW, 0.0, 1.0);
                col = t < 0.5 ? mix(cLeft, cMid, t * 2.0) : mix(cMid, cRight, (t - 0.5) * 2.0);
            }
        }

        // 2. Inactive flat track
        if (trackEnd > trackStart) {
            float cx = clamp(p.x, trackStart, trackEnd);
            float dist = length(vec2(p.x - cx, p.y - cy));
            float a = smoothstep(halfT + 0.9, halfT - 0.6, dist);
            if (a > alpha) {
                alpha = a;
                col = cTrack;
            }
        }

        // 3. M3E Stop indicator dot at right end (fades out when completed)
        if (uProgress < 0.995) {
            float distDot = length(vec2(p.x - stopCx, p.y - cy));
            float aDot = smoothstep(halfT + 0.9, halfT - 0.6, distDot);
            if (aDot > alpha) {
                alpha = aDot;
                col = cRight;
            }
        }

        gl_FragColor = vec4(col, alpha);
    }
)";

inline uint32_t packRgba(uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
    return (static_cast<uint32_t>(a) << 24) |
           (static_cast<uint32_t>(b) << 16) |
           (static_cast<uint32_t>(g) << 8) |
           static_cast<uint32_t>(r);
}

bool hasKeyBit(const uint8_t* bits, int code) {
    return (bits[code / 8] & (1u << (code % 8))) != 0;
}

GLuint compileShader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    if (!s) return 0;
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        glDeleteShader(s);
        return 0;
    }
    return s;
}

GLuint linkQuadProgram(const char* vertSrc, const char* fragSrc) {
    GLuint vs = compileShader(GL_VERTEX_SHADER, vertSrc);
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, fragSrc);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    // Use attribute slots 2 and 3 so BootAnimation's slots 0 and 1 stay untouched.
    glBindAttribLocation(prog, 2, "aPos");
    glBindAttribLocation(prog, 3, "aUv");
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint linked = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

char priorityChar(uint8_t prio) {
    switch (prio) {
        case ANDROID_LOG_FATAL: return 'F';
        case ANDROID_LOG_ERROR: return 'E';
        case ANDROID_LOG_WARN:  return 'W';
        case ANDROID_LOG_INFO:  return 'I';
        case ANDROID_LOG_DEBUG: return 'D';
        default:                return 'V';
    }
}

// Slightly muted palette so the foreground boot animation stays clear above fullscreen logs.
uint32_t priorityColor(uint8_t prio) {
    switch (prio) {
        case ANDROID_LOG_FATAL: return packRgba(235, 95, 105, 255);
        case ANDROID_LOG_ERROR: return packRgba(225, 120, 120, 255);
        case ANDROID_LOG_WARN:  return packRgba(215, 185, 105, 255);
        case ANDROID_LOG_INFO:  return packRgba(130, 195, 165, 255);
        case ANDROID_LOG_DEBUG: return packRgba(125, 165, 215, 255);
        default:                return packRgba(145, 152, 165, 255);
    }
}

std::string extractShortClassName(const std::string& raw) {
    size_t end = raw.find_first_of(" \t\r\n([:;,");
    std::string token = (end == std::string::npos) ? raw : raw.substr(0, end);
    size_t dot = token.rfind('.');
    if (dot != std::string::npos && dot + 1 < token.size()) {
        token = token.substr(dot + 1);
    }
    size_t dollar = token.find('$');
    if (dollar != std::string::npos && dollar > 0) {
        token = token.substr(0, dollar);
    }
    if (token.size() > 36) {
        token.resize(36);
    }
    return token;
}

} // namespace

UwUBootLogHud::UwUBootLogHud() = default;

UwUBootLogHud::~UwUBootLogHud() {
    stop();
}

void UwUBootLogHud::start() {
    if (mRunning.exchange(true)) return;
    mKeyThread = std::thread(&UwUBootLogHud::keyWatcherLoop, this);
    mLogThread = std::thread(&UwUBootLogHud::logReaderLoop, this);
}

void UwUBootLogHud::stop() {
    if (!mRunning.exchange(false)) return;
    exitTerminal();
    if (mKeyThread.joinable()) mKeyThread.join();
    if (mLogThread.joinable()) mLogThread.join();
}

void UwUBootLogHud::onBootExiting() {
    std::lock_guard<std::mutex> lock(mStatusMutex);
    mBootCompleted = true;
    mTargetProgress = 1.0f;
    mCreepCeiling = 1.0f;
    if (mStatusText != "Ready") {
        mStatusText = "Ready";
        mFooterDirty.store(true, std::memory_order_relaxed);
    }
    mTermDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::setTouchGrab(bool grab) {
    std::lock_guard<std::mutex> lock(mTouchFdsMutex);
    if (mTouchGrabbed == grab) return;
    for (int fd : mTouchFds) {
        ioctl(fd, EVIOCGRAB, grab ? 1 : 0);
    }
    mTouchGrabbed = grab;
}

void UwUBootLogHud::enterTerminal() {
    if (mTerminalActive.exchange(true, std::memory_order_relaxed)) return;
    if (mTerminal == nullptr) {
        mTerminal = std::make_unique<UwUBootTerminal>();
    }
    const int texW = mTexWidthAtomic.load(std::memory_order_relaxed);
    const int texH = mTexHeightAtomic.load(std::memory_order_relaxed);
    const int kbH = std::clamp(texH * 33 / 100, 320, 780);
    const int kbTopY = std::max(160, texH - kbH - 12);
    const int headerBotY = std::max(64, texH * 5 / 100 + 44);
    mTermHeaderBottomY.store(headerBotY, std::memory_order_relaxed);
    mTermBottomY.store(kbTopY - 8, std::memory_order_relaxed);
    mTerminal->layoutKeyboard(texW, kbTopY, texH - 8);

    const int cols = std::max(24, (texW - 32) / std::max(8, mBodyFont.cellWidth));
    const int rows = std::max(8, (kbTopY - headerBotY - 16) / std::max(14, mBodyFont.lineHeight));
    const bool ok = mTerminal->start(
            rows, cols,
            [this]() { mTermDirty.store(true, std::memory_order_relaxed); },
            [this]() {
                mTerminalActive.store(false, std::memory_order_relaxed);
                setTouchGrab(false);
                mLogDirty.store(true, std::memory_order_relaxed);
                mFooterDirty.store(true, std::memory_order_relaxed);
            });
    if (!ok) {
        mTerminalActive.store(false, std::memory_order_relaxed);
        return;
    }
    setTouchGrab(true);
    mTermDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::exitTerminal() {
    if (!mTerminalActive.exchange(false, std::memory_order_relaxed)) return;
    setTouchGrab(false);
    if (mTerminal != nullptr) {
        mTerminal->stop();
    }
    mLogDirty.store(true, std::memory_order_relaxed);
    mFooterDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::handlePhysicalKey(int code, bool shift, bool ctrl) {
    if (mTerminal == nullptr || !mTerminal->isRunning()) return;
    switch (code) {
        case KEY_ENTER:
        case KEY_KPENTER:
            mTerminal->writeInput("\r");
            return;
        case KEY_BACKSPACE:
            mTerminal->writeInput("\x7f");
            return;
        case KEY_TAB:
            mTerminal->writeInput("\t");
            return;
        case KEY_ESC:
            mTerminal->writeInput("\x1b");
            return;
        case KEY_UP:
            mTerminal->writeInput("\x1b[A");
            return;
        case KEY_DOWN:
            mTerminal->writeInput("\x1b[B");
            return;
        case KEY_RIGHT:
            mTerminal->writeInput("\x1b[C");
            return;
        case KEY_LEFT:
            mTerminal->writeInput("\x1b[D");
            return;
        case KEY_SPACE:
            mTerminal->writeInput(" ");
            return;
        default:
            break;
    }

    static const struct {
        int code;
        char lower;
        char upper;
    } kKeyMap[] = {
        {KEY_A, 'a', 'A'}, {KEY_B, 'b', 'B'}, {KEY_C, 'c', 'C'}, {KEY_D, 'd', 'D'},
        {KEY_E, 'e', 'E'}, {KEY_F, 'f', 'F'}, {KEY_G, 'g', 'G'}, {KEY_H, 'h', 'H'},
        {KEY_I, 'i', 'I'}, {KEY_J, 'j', 'J'}, {KEY_K, 'k', 'K'}, {KEY_L, 'l', 'L'},
        {KEY_M, 'm', 'M'}, {KEY_N, 'n', 'N'}, {KEY_O, 'o', 'O'}, {KEY_P, 'p', 'P'},
        {KEY_Q, 'q', 'Q'}, {KEY_R, 'r', 'R'}, {KEY_S, 's', 'S'}, {KEY_T, 't', 'T'},
        {KEY_U, 'u', 'U'}, {KEY_V, 'v', 'V'}, {KEY_W, 'w', 'W'}, {KEY_X, 'x', 'X'},
        {KEY_Y, 'y', 'Y'}, {KEY_Z, 'z', 'Z'},
        {KEY_1, '1', '!'}, {KEY_2, '2', '@'}, {KEY_3, '3', '#'}, {KEY_4, '4', '$'},
        {KEY_5, '5', '%'}, {KEY_6, '6', '^'}, {KEY_7, '7', '&'}, {KEY_8, '8', '*'},
        {KEY_9, '9', '('}, {KEY_0, '0', ')'},
        {KEY_MINUS, '-', '_'}, {KEY_EQUAL, '=', '+'}, {KEY_LEFTBRACE, '[', '{'},
        {KEY_RIGHTBRACE, ']', '}'}, {KEY_BACKSLASH, '\\', '|'}, {KEY_SEMICOLON, ';', ':'},
        {KEY_APOSTROPHE, '\'', '"'}, {KEY_GRAVE, '`', '~'}, {KEY_COMMA, ',', '<'},
        {KEY_DOT, '.', '>'}, {KEY_SLASH, '/', '?'},
    };
    for (const auto& entry : kKeyMap) {
        if (entry.code == code) {
            char c = shift ? entry.upper : entry.lower;
            if (ctrl && entry.upper >= 'A' && entry.upper <= 'Z') {
                c = static_cast<char>(entry.upper - '@');
            }
            mTerminal->writeInput(std::string_view(&c, 1));
            return;
        }
    }
}

void UwUBootLogHud::keyWatcherLoop() {
    struct InputDev {
        int fd = -1;
        bool isTouch = false;
        int minX = 0;
        int maxX = 1080;
        int minY = 0;
        int maxY = 2400;
        int rawX = 0;
        int rawY = 0;
        bool touchDown = false;
        bool prevTouchDown = false;
    };

    std::vector<InputDev> devs;
    DIR* dir = opendir("/dev/input");
    if (dir != nullptr) {
        struct dirent* ent = nullptr;
        while ((ent = readdir(dir)) != nullptr) {
            if (strncmp(ent->d_name, "event", 5) != 0) continue;
            std::string path = std::string("/dev/input/") + ent->d_name;
            int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
            if (fd < 0) continue;
            uint8_t keyBits[(KEY_MAX + 7) / 8] = {};
            uint8_t absBits[(ABS_MAX + 7) / 8] = {};
            const bool hasKeys =
                    ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keyBits)), keyBits) >= 0 &&
                    (hasKeyBit(keyBits, KEY_VOLUMEDOWN) || hasKeyBit(keyBits, KEY_VOLUMEUP) ||
                     hasKeyBit(keyBits, KEY_ENTER));
            const bool hasTouch =
                    ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absBits)), absBits) >= 0 &&
                    hasKeyBit(absBits, ABS_MT_POSITION_X) && hasKeyBit(absBits, ABS_MT_POSITION_Y);

            if (hasKeys || hasTouch) {
                InputDev dev;
                dev.fd = fd;
                dev.isTouch = hasTouch;
                if (hasTouch) {
                    struct input_absinfo absX {};
                    struct input_absinfo absY {};
                    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &absX) >= 0 &&
                        absX.maximum > absX.minimum) {
                        dev.minX = absX.minimum;
                        dev.maxX = absX.maximum;
                    }
                    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &absY) >= 0 &&
                        absY.maximum > absY.minimum) {
                        dev.minY = absY.minimum;
                        dev.maxY = absY.maximum;
                    }
                    std::lock_guard<std::mutex> lock(mTouchFdsMutex);
                    mTouchFds.push_back(fd);
                }
                devs.push_back(dev);
            } else {
                close(fd);
            }
        }
        closedir(dir);
    }

    if (devs.empty()) return;

    std::vector<struct pollfd> pfds(devs.size());
    for (size_t i = 0; i < devs.size(); ++i) {
        pfds[i].fd = devs[i].fd;
        pfds[i].events = POLLIN;
    }

    bool volUpHeld = false;
    bool volDownHeld = false;
    bool physShiftHeld = false;
    bool physCtrlHeld = false;

    while (mRunning.load(std::memory_order_relaxed)) {
        int ret = poll(pfds.data(), pfds.size(), 100);
        if (ret <= 0) continue;
        for (size_t i = 0; i < pfds.size(); ++i) {
            if (!(pfds[i].revents & POLLIN)) continue;
            InputDev& dev = devs[i];
            struct input_event ev;
            while (read(dev.fd, &ev, sizeof(ev)) == static_cast<ssize_t>(sizeof(ev))) {
                if (ev.type == EV_KEY) {
                    if (ev.code == KEY_LEFTSHIFT || ev.code == KEY_RIGHTSHIFT) {
                        physShiftHeld = (ev.value != 0);
                        continue;
                    }
                    if (ev.code == KEY_LEFTCTRL || ev.code == KEY_RIGHTCTRL) {
                        physCtrlHeld = (ev.value != 0);
                        continue;
                    }
                    if (ev.code == KEY_VOLUMEUP) {
                        volUpHeld = (ev.value != 0);
                    } else if (ev.code == KEY_VOLUMEDOWN) {
                        volDownHeld = (ev.value != 0);
                    } else if (ev.code == BTN_TOUCH && dev.isTouch) {
                        dev.touchDown = (ev.value != 0);
                        continue;
                    }

                    if (ev.value == 1) {
                        const bool termActive = mTerminalActive.load(std::memory_order_relaxed);
                        if (termActive) {
                            if (ev.code == KEY_VOLUMEDOWN) {
                                exitTerminal();
                            } else if (ev.code != KEY_VOLUMEUP) {
                                handlePhysicalKey(ev.code, physShiftHeld, physCtrlHeld);
                            }
                        } else {
                            // Vol+ + Vol- chord while BootConsole log HUD is visible opens terminal.
                            if (mVisible.load(std::memory_order_relaxed) && volUpHeld && volDownHeld) {
                                enterTerminal();
                            } else if (ev.code == KEY_VOLUMEDOWN) {
                                bool next = !mVisible.load(std::memory_order_relaxed);
                                mVisible.store(next, std::memory_order_relaxed);
                                if (next) mLogDirty.store(true, std::memory_order_relaxed);
                                mFooterDirty.store(true, std::memory_order_relaxed);
                            } else if (ev.code == KEY_VOLUMEUP &&
                                       mVisible.load(std::memory_order_relaxed)) {
                                int cur = mFilterMode.load(std::memory_order_relaxed);
                                int next = (cur + 1) % static_cast<int>(FilterMode::kCount);
                                mFilterMode.store(next, std::memory_order_relaxed);
                                mLogDirty.store(true, std::memory_order_relaxed);
                                mFooterDirty.store(true, std::memory_order_relaxed);
                            }
                        }
                    }
                } else if (ev.type == EV_ABS && dev.isTouch) {
                    if (ev.code == ABS_MT_POSITION_X) {
                        dev.rawX = ev.value;
                    } else if (ev.code == ABS_MT_POSITION_Y) {
                        dev.rawY = ev.value;
                    } else if (ev.code == ABS_MT_TRACKING_ID) {
                        dev.touchDown = (ev.value >= 0);
                    }
                } else if (ev.type == EV_SYN && ev.code == SYN_REPORT && dev.isTouch) {
                    const int texW = mTexWidthAtomic.load(std::memory_order_relaxed);
                    const int texH = mTexHeightAtomic.load(std::memory_order_relaxed);
                    const int spanX = std::max(1, dev.maxX - dev.minX);
                    const int spanY = std::max(1, dev.maxY - dev.minY);
                    const int tx = std::clamp(
                            static_cast<int>(static_cast<int64_t>(dev.rawX - dev.minX) * texW / spanX),
                            0, texW - 1);
                    const int ty = std::clamp(
                            static_cast<int>(static_cast<int64_t>(dev.rawY - dev.minY) * texH / spanY),
                            0, texH - 1);

                    if (mTerminalActive.load(std::memory_order_relaxed) && mTerminal != nullptr) {
                        if (dev.touchDown && !dev.prevTouchDown) {
                            bool exitReq = false;
                            if (mTerminal->onTouchDown(
                                        tx, ty, mTermHeaderBottomY.load(std::memory_order_relaxed),
                                        mTermBottomY.load(std::memory_order_relaxed), &exitReq)) {
                                if (exitReq) {
                                    exitTerminal();
                                } else {
                                    mTermDirty.store(true, std::memory_order_relaxed);
                                }
                            }
                        } else if (dev.touchDown && dev.prevTouchDown) {
                            if (mTerminal->onTouchMove(tx, ty)) {
                                mTermDirty.store(true, std::memory_order_relaxed);
                            }
                        } else if (!dev.touchDown && dev.prevTouchDown) {
                            if (mTerminal->onTouchUp(tx, ty)) {
                                mTermDirty.store(true, std::memory_order_relaxed);
                            }
                        }
                    } else if (mVisible.load(std::memory_order_relaxed) &&
                               dev.touchDown && !dev.prevTouchDown) {
                        // Tapping the BootConsole bottom footer bar opens the interactive terminal.
                        if (ty >= texH - std::max(140, texH * 9 / 100)) {
                            enterTerminal();
                        }
                    }
                    dev.prevTouchDown = dev.touchDown;
                }
            }
        }
    }

    setTouchGrab(false);
    {
        std::lock_guard<std::mutex> lock(mTouchFdsMutex);
        mTouchFds.clear();
    }
    for (const auto& dev : devs) close(dev.fd);
}

void UwUBootLogHud::pollBootProperties() {
    char prop[PROPERTY_VALUE_MAX] = {};
    if (!mZygoteSeen) {
        property_get("init.svc.zygote", prop, "");
        if (strcmp(prop, "running") == 0) {
            mZygoteSeen = true;
            advanceMilestone(0.14f, 0.23f, "Starting Zygote...");
        }
    }
    property_get("sys.boot_completed", prop, "0");
    if (strcmp(prop, "1") == 0) {
        onBootExiting();
    }
}

void UwUBootLogHud::advanceMilestone(float targetProgress, float creepCeiling,
                                     const std::string& statusText) {
    std::lock_guard<std::mutex> lock(mStatusMutex);
    if (mBootCompleted) return;
    if (targetProgress > mTargetProgress) {
        mTargetProgress = std::min(0.98f, targetProgress);
    }
    if (creepCeiling > mCreepCeiling) {
        mCreepCeiling = std::min(0.96f, creepCeiling);
    }
    if (!statusText.empty() && statusText != mStatusText) {
        mStatusText = statusText;
        mFooterDirty.store(true, std::memory_order_relaxed);
    }
}

void UwUBootLogHud::updateBootMilestone(const std::string& tag, const std::string& body) {
    if (tag == "Zygote" || tag == "Zygote64") {
        if (body.find("preload") != std::string::npos ||
            body.find("Preload") != std::string::npos) {
            advanceMilestone(0.20f, 0.27f, "Preloading framework...");
        }
        return;
    }

    if (tag == "SystemServer") {
        if (body.find("Entered the Android system server") != std::string::npos) {
            advanceMilestone(0.28f, 0.34f, "Starting SystemServer...");
        }
        return;
    }

    if (tag == "SystemServiceManager") {
        static constexpr const char kStartingPrefix[] = "Starting ";
        static constexpr const char kPhasePrefix[] = "Starting phase ";
        if (body.rfind(kPhasePrefix, 0) == 0) {
            int phase = atoi(body.c_str() + sizeof(kPhasePrefix) - 1);
            if (phase >= 600) {
                advanceMilestone(0.84f, 0.92f, "Starting SystemUI...");
            } else if (phase >= 550) {
                advanceMilestone(0.76f, 0.83f, "Starting ActivityManager...");
            } else if (phase >= 520) {
                advanceMilestone(0.72f, 0.76f, "Device services ready...");
            } else if (phase >= 500) {
                advanceMilestone(0.68f, 0.72f, "System services ready...");
            } else if (phase >= 480) {
                advanceMilestone(0.64f, 0.68f, "Preparing lock settings...");
            } else if (phase >= 100) {
                advanceMilestone(0.34f, 0.44f, "Waiting for display...");
            }
        } else if (body.rfind(kStartingPrefix, 0) == 0) {
            std::string cls = extractShortClassName(body.substr(sizeof(kStartingPrefix) - 1));
            if (!cls.empty()) {
                int count = 0;
                {
                    std::lock_guard<std::mutex> lock(mStatusMutex);
                    count = ++mStartedServiceCount;
                }
                float prog = 0.30f + std::min(0.33f, static_cast<float>(count) * 0.0042f);
                advanceMilestone(prog, std::min(0.64f, prog + 0.04f), "Starting " + cls + "...");
            }
        }
        return;
    }

    if (tag == "SystemServerTiming") {
        if (body.rfind("StartPackageManagerService", 0) == 0) {
            advanceMilestone(0.40f, 0.50f, "Starting PackageManagerService...");
        } else if (body.rfind("StartBootstrapServices", 0) == 0) {
            advanceMilestone(0.30f, 0.38f, "Starting bootstrap services...");
        } else if (body.rfind("StartCoreServices", 0) == 0) {
            advanceMilestone(0.48f, 0.56f, "Starting core services...");
        } else if (body.rfind("StartOtherServices", 0) == 0) {
            advanceMilestone(0.54f, 0.64f, "Starting system services...");
        } else if (body.rfind("Start", 0) == 0 && body.size() > 5) {
            std::string name = extractShortClassName(body.substr(5));
            if (name.size() >= 4 && name.find("Phase") == std::string::npos) {
                float curProg = 0.0f;
                {
                    std::lock_guard<std::mutex> lock(mStatusMutex);
                    curProg = mTargetProgress;
                }
                if (curProg < 0.64f) {
                    advanceMilestone(curProg, std::min(0.64f, curProg + 0.03f),
                                     "Starting " + name + "...");
                }
            }
        }
        return;
    }

    if (tag == "PackageManager") {
        if (body.find("Time to scan") != std::string::npos) {
            advanceMilestone(0.48f, 0.56f, "Package scan complete...");
        }
        return;
    }

    if (tag == "SystemUI" || tag == "KeyguardViewMediator" || tag == "SystemUIService") {
        float curProg = 0.0f;
        {
            std::lock_guard<std::mutex> lock(mStatusMutex);
            curProg = mTargetProgress;
        }
        if (curProg >= 0.80f) {
            advanceMilestone(0.91f, 0.96f, "Preparing Lockscreen...");
        }
    }
}

void UwUBootLogHud::logReaderLoop() {
    struct logger_list* list = nullptr;
    while (mRunning.load(std::memory_order_relaxed) && list == nullptr) {
        pollBootProperties();
        list = android_logger_list_alloc(ANDROID_LOG_NONBLOCK, 400, 0);
        if (list != nullptr) {
            bool opened = false;
            if (android_logger_open(list, LOG_ID_CRASH) != nullptr) opened = true;
            if (android_logger_open(list, LOG_ID_SYSTEM) != nullptr) opened = true;
            if (android_logger_open(list, LOG_ID_MAIN) != nullptr) opened = true;
            if (!opened) {
                android_logger_list_free(list);
                list = nullptr;
            }
        }
        if (list == nullptr) {
            std::this_thread::sleep_for(std::chrono::milliseconds(150));
        }
    }
    if (list == nullptr) return;

    struct log_msg msg;
    int idleTicks = 0;
    while (mRunning.load(std::memory_order_relaxed)) {
        int ret = android_logger_list_read(list, &msg);
        if (ret <= 0) {
            if (++idleTicks >= 4) {
                idleTicks = 0;
                pollBootProperties();
            }
            if (ret == -EAGAIN || ret == 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                continue;
            }
            if (ret == -EINTR) continue;
            std::this_thread::sleep_for(std::chrono::milliseconds(100));
            continue;
        }

        const char* payload = msg.msg();
        if (payload == nullptr || msg.entry.len < 2) continue;

        uint8_t prio = static_cast<uint8_t>(payload[0]);
        const bool isCrash = (msg.id() == LOG_ID_CRASH);
        if (isCrash && prio < ANDROID_LOG_ERROR) prio = ANDROID_LOG_FATAL;

        const char* tag = payload + 1;
        size_t payloadLen = msg.entry.len;
        const void* nul = memchr(tag, '\0', payloadLen - 1);
        if (nul == nullptr) continue;

        const char* tagEnd = static_cast<const char*>(nul);
        std::string tagStr(tag, static_cast<size_t>(tagEnd - tag));
        const char* body = tagEnd + 1;
        size_t bodyOffset = static_cast<size_t>(body - payload);
        if (bodyOffset >= payloadLen) continue;
        size_t bodyLen = payloadLen - bodyOffset;
        while (bodyLen > 0 && (body[bodyLen - 1] == '\0' || body[bodyLen - 1] == '\n' ||
                               body[bodyLen - 1] == '\r')) {
            --bodyLen;
        }

        std::string bodyStr(body, bodyLen);
        updateBootMilestone(tagStr, bodyStr);

        std::string prefix;
        prefix.push_back('[');
        prefix.push_back(priorityChar(prio));
        prefix.append("] ");
        prefix.append(tagStr);
        prefix.append(": ");

        size_t pos = 0;
        while (pos < bodyLen) {
            size_t nl = pos;
            while (nl < bodyLen && body[nl] != '\n' && body[nl] != '\r') ++nl;
            if (nl > pos) {
                std::string line = (pos == 0) ? prefix : "    ";
                line.append(body + pos, nl - pos);
                appendLine(prio, isCrash, line);
            }
            pos = nl + 1;
        }
    }

    android_logger_list_free(list);
}

bool UwUBootLogHud::matchesFilter(const LogLine& line, FilterMode mode) const {
    if (line.isCrash) return true;
    switch (mode) {
        case FilterMode::kWarnAndAbove:
            return line.priority >= ANDROID_LOG_WARN;
        case FilterMode::kErrorAndAbove:
            return line.priority >= ANDROID_LOG_ERROR;
        case FilterMode::kInfoAndAbove:
            return line.priority >= ANDROID_LOG_INFO;
        case FilterMode::kAll:
        default:
            return true;
    }
}

const char* UwUBootLogHud::filterLabel(FilterMode mode) const {
    switch (mode) {
        case FilterMode::kWarnAndAbove:  return "W/E/F";
        case FilterMode::kErrorAndAbove: return "E/F";
        case FilterMode::kInfoAndAbove:  return "I/W/E/F";
        case FilterMode::kAll:           return "ALL";
        default:                         return "W/E/F";
    }
}

void UwUBootLogHud::appendLine(uint8_t priority, bool isCrash, const std::string& text) {
    LogLine entry{priority, isCrash, text};
    const auto mode = static_cast<FilterMode>(mFilterMode.load(std::memory_order_relaxed));
    const bool visibleNow = matchesFilter(entry, mode);
    {
        std::lock_guard<std::mutex> lock(mLinesMutex);
        mLines.push_back(std::move(entry));
        if (mLines.size() > kMaxStoredLines) {
            mLines.pop_front();
        }
    }
    if (visibleNow) {
        mLogDirty.store(true, std::memory_order_relaxed);
    }
}

void UwUBootLogHud::loadFontSet(FontSet& font, int pixelSize) {
    if (pixelSize == font.pixelSize && font.hasVectorFont) return;

    font.pixelSize = pixelSize;
    font.hasVectorFont = false;
    for (auto& g : font.glyphs) {
        g = Glyph{};
    }

    BootFontData loaded;
    if (loadBootFontAsciiGlyphs(kFontPaths, sizeof(kFontPaths) / sizeof(kFontPaths[0]),
                                pixelSize, &loaded)) {
        for (size_t i = 0; i < font.glyphs.size(); ++i) {
            font.glyphs[i].width = loaded.glyphs[i].width;
            font.glyphs[i].height = loaded.glyphs[i].height;
            font.glyphs[i].bearingX = loaded.glyphs[i].bearingX;
            font.glyphs[i].bearingY = loaded.glyphs[i].bearingY;
            font.glyphs[i].advance = loaded.glyphs[i].advance;
            font.glyphs[i].bitmap = std::move(loaded.glyphs[i].bitmap);
        }
        font.cellWidth = loaded.cellWidth;
        font.lineHeight = loaded.lineHeight;
        font.ascender = loaded.ascender;
        font.hasVectorFont = true;
    } else {
        font.cellWidth = kFallbackCharW * kFallbackScale;
        font.lineHeight = (kFallbackCharH + 2) * kFallbackScale;
        font.ascender = kFallbackCharH * kFallbackScale;
    }
}

bool UwUBootLogHud::ensureGlReady() {
    if (mGlInitialized) return true;
    if (mGlFailed) return false;

    mTexProgram = linkQuadProgram(kVertShader, kTexFragShader);
    mWavyProgram = linkQuadProgram(kVertShader, kWavyFragShader);
    if (!mTexProgram || !mWavyProgram) {
        if (mTexProgram) {
            glDeleteProgram(mTexProgram);
            mTexProgram = 0;
        }
        if (mWavyProgram) {
            glDeleteProgram(mWavyProgram);
            mWavyProgram = 0;
        }
        mGlFailed = true;
        return false;
    }

    mTexPosLoc = glGetAttribLocation(mTexProgram, "aPos");
    mTexUvLoc = glGetAttribLocation(mTexProgram, "aUv");
    mTexSamplerLoc = glGetUniformLocation(mTexProgram, "uTex");

    mWavyPosLoc = glGetAttribLocation(mWavyProgram, "aPos");
    mWavyUvLoc = glGetAttribLocation(mWavyProgram, "aUv");
    mWavyResLoc = glGetUniformLocation(mWavyProgram, "uRes");
    mWavyProgressLoc = glGetUniformLocation(mWavyProgram, "uProgress");
    mWavyPhaseLoc = glGetUniformLocation(mWavyProgram, "uPhase");
    mWavyAmpLoc = glGetUniformLocation(mWavyProgram, "uAmp");
    mWavyThicknessLoc = glGetUniformLocation(mWavyProgram, "uThickness");
    mWavyWavelengthLoc = glGetUniformLocation(mWavyProgram, "uWavelength");

    auto initTex = [](GLuint* tex) {
        glGenTextures(1, tex);
        glBindTexture(GL_TEXTURE_2D, *tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    };
    initTex(&mLogTexture);
    initTex(&mFooterTexture);

    mGlInitialized = true;
    return true;
}

void UwUBootLogHud::ensureMetrics(int displayWidth, int displayHeight) {
    if (displayWidth == mDisplayWidth && displayHeight == mDisplayHeight) return;

    mDisplayWidth = displayWidth;
    mDisplayHeight = displayHeight;
    mTexWidth = std::min(displayWidth, 1080);
    mTexHeight = std::max(
            1, static_cast<int>(static_cast<int64_t>(displayHeight) * mTexWidth / displayWidth));
    mTexWidthAtomic.store(mTexWidth, std::memory_order_relaxed);
    mTexHeightAtomic.store(mTexHeight, std::memory_order_relaxed);
    mPaddingX = std::max(16, mTexWidth * 3 / 100);
    mPaddingTop = std::max(24, mTexHeight * 5 / 100);
    mPaddingBottom = std::max(12, mTexHeight / 160);

    const int shortTex = std::min(mTexWidth, mTexHeight);
    const int bodyFontSize = std::clamp(shortTex * 16 / 1080, 12, 20);
    const int footerFontSize = std::clamp(shortTex * 20 / 1080, 15, 24);
    loadFontSet(mBodyFont, bodyFontSize);
    loadFontSet(mFooterFont, footerFontSize);

    mFooterHeight = mFooterFont.lineHeight + 16;
    mLogTexAllocated = false;
    mFooterTexAllocated = false;
    mLogDirty.store(true, std::memory_order_relaxed);
    mFooterDirty.store(true, std::memory_order_relaxed);
    mTermDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::ensureLogTexture() {
    if (mLogTexAllocated) return;
    mLogPixels.assign(static_cast<size_t>(mTexWidth) * static_cast<size_t>(mTexHeight),
                      packRgba(0, 0, 0, 255));
    glBindTexture(GL_TEXTURE_2D, mLogTexture);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, mTexWidth, mTexHeight, 0, GL_RGBA,
                 GL_UNSIGNED_BYTE, mLogPixels.data());
    mLogTexAllocated = true;
    mLogDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::ensureFooterTexture() {
    if (mFooterTexAllocated) return;
    mFooterPixels.assign(static_cast<size_t>(mTexWidth) * static_cast<size_t>(mFooterHeight),
                         packRgba(0, 0, 0, 0));
    glBindTexture(GL_TEXTURE_2D, mFooterTexture);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, mTexWidth, mFooterHeight, 0, GL_RGBA,
                 GL_UNSIGNED_BYTE, mFooterPixels.data());
    mFooterTexAllocated = true;
    mFooterDirty.store(true, std::memory_order_relaxed);
}

void UwUBootLogHud::blendPixel(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y,
                               uint8_t r, uint8_t g, uint8_t b, uint8_t alpha) {
    if (x < 0 || x >= bufW || y < 0 || y >= bufH || alpha == 0) return;
    uint32_t& dst = buf[static_cast<size_t>(y) * static_cast<size_t>(bufW) +
                        static_cast<size_t>(x)];
    const uint32_t da = (dst >> 24) & 0xFFu;
    if (da == 0) {
        dst = packRgba(r, g, b, alpha);
        return;
    }
    if (alpha == 255) {
        dst = packRgba(r, g, b, 255);
        return;
    }
    const uint32_t dr = dst & 0xFFu;
    const uint32_t dg = (dst >> 8) & 0xFFu;
    const uint32_t db = (dst >> 16) & 0xFFu;
    const uint32_t a = alpha;
    const uint32_t invA = 255u - a;
    const uint8_t outR = static_cast<uint8_t>((r * a + dr * invA) / 255u);
    const uint8_t outG = static_cast<uint8_t>((g * a + dg * invA) / 255u);
    const uint8_t outB = static_cast<uint8_t>((b * a + db * invA) / 255u);
    const uint8_t outA = static_cast<uint8_t>(std::min<uint32_t>(255u, a + (da * invA) / 255u));
    dst = packRgba(outR, outG, outB, outA);
}

void UwUBootLogHud::drawChar(std::vector<uint32_t>& buf, int bufW, int bufH, const FontSet& font,
                             int x, int baselineY, char c, uint32_t rgba) {
    unsigned char uc = static_cast<unsigned char>(c);
    if (uc < 32 || uc > 126) uc = '?';
    const uint8_t r = static_cast<uint8_t>(rgba & 0xFFu);
    const uint8_t g = static_cast<uint8_t>((rgba >> 8) & 0xFFu);
    const uint8_t b = static_cast<uint8_t>((rgba >> 16) & 0xFFu);

    if (font.hasVectorFont) {
        const Glyph& glyph = font.glyphs[static_cast<size_t>(uc - 32)];
        const int drawX = x + glyph.bearingX;
        const int drawY = baselineY - glyph.bearingY;
        for (int row = 0; row < glyph.height; ++row) {
            const int py = drawY + row;
            if (py < 0 || py >= bufH) continue;
            const uint8_t* srcRow =
                    glyph.bitmap.data() + static_cast<size_t>(row) * static_cast<size_t>(glyph.width);
            for (int col = 0; col < glyph.width; ++col) {
                const uint8_t cov = srcRow[col];
                if (cov != 0) {
                    blendPixel(buf, bufW, bufH, drawX + col, py, r, g, b, cov);
                }
            }
        }
        return;
    }

    const uint8_t* glyph = kFont8x8[uc - 32];
    const int topY = baselineY - font.ascender;
    for (int row = 0; row < kFallbackCharH; ++row) {
        const uint8_t bits = glyph[row];
        for (int col = 0; col < kFallbackCharW; ++col) {
            if (bits & (0x80u >> col)) {
                for (int sy = 0; sy < kFallbackScale; ++sy) {
                    for (int sx = 0; sx < kFallbackScale; ++sx) {
                        blendPixel(buf, bufW, bufH, x + col * kFallbackScale + sx,
                                   topY + row * kFallbackScale + sy, r, g, b, 255);
                    }
                }
            }
        }
    }
}

void UwUBootLogHud::drawString(std::vector<uint32_t>& buf, int bufW, int bufH, const FontSet& font,
                               int x, int baselineY, const std::string& s, uint32_t rgba,
                               int maxChars) {
    const int count = std::min(static_cast<int>(s.size()), maxChars);
    int penX = x;
    for (int i = 0; i < count; ++i) {
        drawChar(buf, bufW, bufH, font, penX, baselineY, s[static_cast<size_t>(i)], rgba);
        penX += font.cellWidth;
    }
}

void UwUBootLogHud::rebuildLogBitmap() {
    std::fill(mLogPixels.begin(), mLogPixels.end(), packRgba(0, 0, 0, 255));

    const auto mode = static_cast<FilterMode>(mFilterMode.load(std::memory_order_relaxed));
    const int usableW = std::max(mBodyFont.cellWidth, mTexWidth - mPaddingX * 2);
    const int maxChars = std::max(1, usableW / mBodyFont.cellWidth);

    std::vector<LogLine> snapshot;
    {
        std::lock_guard<std::mutex> lock(mLinesMutex);
        snapshot.assign(mLines.begin(), mLines.end());
    }

    // Reserve space at the bottom for the M3E wavy progress bar + footer text.
    const int bottomReserve = mPaddingBottom + mFooterHeight + 36;
    const int startTopY = mPaddingTop;
    const int bodyBottomY = std::max(startTopY + mBodyFont.lineHeight, mTexHeight - bottomReserve);
    const int usableH = std::max(mBodyFont.lineHeight, bodyBottomY - startTopY);
    const int maxVisible = std::max(1, usableH / mBodyFont.lineHeight);

    struct WrappedLine {
        uint8_t priority;
        bool hasBadge;
        std::string text;
    };

    std::vector<WrappedLine> wrapped;
    wrapped.reserve(snapshot.size());
    for (const auto& entry : snapshot) {
        if (!matchesFilter(entry, mode)) continue;
        size_t offset = 0;
        while (offset < entry.text.size()) {
            size_t chunk = std::min(static_cast<size_t>(maxChars), entry.text.size() - offset);
            const bool isBadgeLine =
                    (offset == 0 && entry.text.size() >= 3 && entry.text[0] == '[' &&
                     entry.text[2] == ']');
            wrapped.push_back(WrappedLine{entry.priority, isBadgeLine,
                                          entry.text.substr(offset, chunk)});
            offset += chunk;
        }
    }

    const uint32_t bodyColor = packRgba(158, 166, 178, 255);
    if (wrapped.empty()) {
        std::string emptyText = std::string("Waiting for [") + filterLabel(mode) + "] logs...";
        drawString(mLogPixels, mTexWidth, mTexHeight, mBodyFont, mPaddingX,
                   startTopY + mBodyFont.ascender, emptyText, packRgba(120, 130, 145, 255),
                   maxChars);
    } else {
        const size_t first = wrapped.size() > static_cast<size_t>(maxVisible)
                                     ? wrapped.size() - static_cast<size_t>(maxVisible)
                                     : 0;
        int baselineY = startTopY + mBodyFont.ascender;
        for (size_t i = first; i < wrapped.size(); ++i) {
            const auto& row = wrapped[i];
            if (row.hasBadge && row.text.size() >= 3) {
                drawString(mLogPixels, mTexWidth, mTexHeight, mBodyFont, mPaddingX, baselineY,
                           row.text.substr(0, 3), priorityColor(row.priority), 3);
                if (row.text.size() > 3) {
                    drawString(mLogPixels, mTexWidth, mTexHeight, mBodyFont,
                               mPaddingX + 3 * mBodyFont.cellWidth, baselineY, row.text.substr(3),
                               bodyColor, maxChars - 3);
                }
            } else {
                drawString(mLogPixels, mTexWidth, mTexHeight, mBodyFont, mPaddingX, baselineY,
                           row.text, bodyColor, maxChars);
            }
            baselineY += mBodyFont.lineHeight;
        }
    }
}

void UwUBootLogHud::rebuildFooterBitmap(bool hudVisible) {
    std::fill(mFooterPixels.begin(), mFooterPixels.end(), packRgba(0, 0, 0, 0));

    std::string status;
    {
        std::lock_guard<std::mutex> lock(mStatusMutex);
        status = mStatusText;
    }

    const int usableW = std::max(mFooterFont.cellWidth, mTexWidth - mPaddingX * 2);
    const int maxChars = std::max(1, usableW / mFooterFont.cellWidth);
    const int baselineY = 6 + mFooterFont.ascender;

    if (!hudVisible) {
        const uint32_t statusColor = packRgba(140, 150, 166, 255);
        const int chars = std::min(static_cast<int>(status.size()), maxChars);
        const int startX = std::max(mPaddingX, (mTexWidth - chars * mFooterFont.cellWidth) / 2);
        drawString(mFooterPixels, mTexWidth, mFooterHeight, mFooterFont, startX, baselineY,
                   status, statusColor, chars);
        return;
    }

    static constexpr const char kBrand[] = "uwuAOSP";
    static const uint32_t kBrandColors[7] = {
        packRgba(141, 227, 253, 255),
        packRgba(146, 216, 252, 255),
        packRgba(151, 206, 251, 255),
        packRgba(155, 195, 251, 255),
        packRgba(166, 203, 252, 255),
        packRgba(177, 211, 252, 255),
        packRgba(188, 219, 253, 255),
    };
    const auto mode = static_cast<FilterMode>(mFilterMode.load(std::memory_order_relaxed));
    const std::string suffix = std::string(" BootConsole [") + filterLabel(mode) + "] - " + status;
    const int totalChars = std::min(7 + static_cast<int>(suffix.size()), maxChars);
    const int startX = std::max(mPaddingX, (mTexWidth - totalChars * mFooterFont.cellWidth) / 2);
    const int brandLen = std::min(7, totalChars);
    for (int i = 0; i < brandLen; ++i) {
        drawChar(mFooterPixels, mTexWidth, mFooterHeight, mFooterFont,
                 startX + i * mFooterFont.cellWidth, baselineY, kBrand[i], kBrandColors[i]);
    }
    if (totalChars > brandLen) {
        drawString(mFooterPixels, mTexWidth, mFooterHeight, mFooterFont,
                   startX + brandLen * mFooterFont.cellWidth, baselineY, suffix,
                   packRgba(165, 185, 210, 255), totalChars - brandLen);
    }
}

void UwUBootLogHud::drawBackground(int displayWidth, int displayHeight) {
    if (!mVisible.load(std::memory_order_relaxed)) return;
    if (displayWidth <= 0 || displayHeight <= 0) return;

    GLint prevActiveTex = GL_TEXTURE0;
    GLint prevTex = 0;
    GLint prevProgram = 0;
    glGetIntegerv(GL_ACTIVE_TEXTURE, &prevActiveTex);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex);
    glGetIntegerv(GL_CURRENT_PROGRAM, &prevProgram);
    const GLboolean prevScissor = glIsEnabled(GL_SCISSOR_TEST);
    const GLboolean prevBlend = glIsEnabled(GL_BLEND);

    if (!ensureGlReady()) {
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
        glActiveTexture(static_cast<GLenum>(prevActiveTex));
        return;
    }

    ensureMetrics(displayWidth, displayHeight);
    ensureLogTexture();

    glBindTexture(GL_TEXTURE_2D, mLogTexture);
    if (mLogDirty.exchange(false, std::memory_order_relaxed)) {
        rebuildLogBitmap();
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, mTexWidth, mTexHeight, GL_RGBA,
                        GL_UNSIGNED_BYTE, mLogPixels.data());
    }

    static const GLfloat kVerts[] = {
        -1.0f, -1.0f,
         1.0f, -1.0f,
        -1.0f,  1.0f,
         1.0f,  1.0f,
    };
    static const GLfloat kUvs[] = {
        0.0f, 1.0f,
        1.0f, 1.0f,
        0.0f, 0.0f,
        1.0f, 0.0f,
    };

    if (prevScissor) glDisable(GL_SCISSOR_TEST);
    if (prevBlend) glDisable(GL_BLEND);

    glUseProgram(mTexProgram);
    glUniform1i(mTexSamplerLoc, 0);
    glEnableVertexAttribArray(mTexPosLoc);
    glEnableVertexAttribArray(mTexUvLoc);
    glVertexAttribPointer(mTexPosLoc, 2, GL_FLOAT, GL_FALSE, 0, kVerts);
    glVertexAttribPointer(mTexUvLoc, 2, GL_FLOAT, GL_FALSE, 0, kUvs);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(mTexPosLoc);
    glDisableVertexAttribArray(mTexUvLoc);

    if (prevBlend) glEnable(GL_BLEND);
    if (prevScissor) glEnable(GL_SCISSOR_TEST);
    glUseProgram(prevProgram);
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
    glActiveTexture(static_cast<GLenum>(prevActiveTex));
}

void UwUBootLogHud::drawWavyProgress(int displayWidth, int displayHeight, float x0Px, float x1Px,
                                     float cyPx, float progress, float phase, float ampPx,
                                     float thicknessPx, float wavelengthPx) {
    const float boxW = std::max(1.0f, x1Px - x0Px);
    const float boxH = std::max(24.0f, (ampPx + thicknessPx) * 2.0f + 8.0f);
    const float yTopPx = cyPx - boxH * 0.5f;
    const float yBotPx = cyPx + boxH * 0.5f;

    const float ndcX0 = (x0Px / static_cast<float>(displayWidth)) * 2.0f - 1.0f;
    const float ndcX1 = (x1Px / static_cast<float>(displayWidth)) * 2.0f - 1.0f;
    const float ndcYTop = 1.0f - (yTopPx / static_cast<float>(displayHeight)) * 2.0f;
    const float ndcYBot = 1.0f - (yBotPx / static_cast<float>(displayHeight)) * 2.0f;

    const GLfloat verts[] = {
        ndcX0, ndcYBot,
        ndcX1, ndcYBot,
        ndcX0, ndcYTop,
        ndcX1, ndcYTop,
    };
    static const GLfloat kUvs[] = {
        0.0f, 1.0f,
        1.0f, 1.0f,
        0.0f, 0.0f,
        1.0f, 0.0f,
    };

    glUseProgram(mWavyProgram);
    glUniform2f(mWavyResLoc, boxW, boxH);
    glUniform1f(mWavyProgressLoc, progress);
    glUniform1f(mWavyPhaseLoc, phase);
    glUniform1f(mWavyAmpLoc, ampPx);
    glUniform1f(mWavyThicknessLoc, thicknessPx);
    glUniform1f(mWavyWavelengthLoc, wavelengthPx);

    glEnableVertexAttribArray(mWavyPosLoc);
    glEnableVertexAttribArray(mWavyUvLoc);
    glVertexAttribPointer(mWavyPosLoc, 2, GL_FLOAT, GL_FALSE, 0, verts);
    glVertexAttribPointer(mWavyUvLoc, 2, GL_FLOAT, GL_FALSE, 0, kUvs);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(mWavyPosLoc);
    glDisableVertexAttribArray(mWavyUvLoc);
}

void UwUBootLogHud::drawOverlay(int displayWidth, int displayHeight) {
    if (displayWidth <= 0 || displayHeight <= 0) return;

    GLint prevActiveTex = GL_TEXTURE0;
    GLint prevTex = 0;
    GLint prevProgram = 0;
    glGetIntegerv(GL_ACTIVE_TEXTURE, &prevActiveTex);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex);
    glGetIntegerv(GL_CURRENT_PROGRAM, &prevProgram);
    const GLboolean prevScissor = glIsEnabled(GL_SCISSOR_TEST);
    const GLboolean prevBlend = glIsEnabled(GL_BLEND);

    if (!ensureGlReady()) {
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
        glActiveTexture(static_cast<GLenum>(prevActiveTex));
        return;
    }

    ensureMetrics(displayWidth, displayHeight);
    ensureFooterTexture();

    // Advance smooth animation timers.
    const auto now = std::chrono::steady_clock::now();
    float dt = 1.0f / 60.0f;
    if (mHasLastFrameTime) {
        dt = std::chrono::duration<float>(now - mLastFrameTime).count();
        dt = std::clamp(dt, 0.001f, 0.08f);
    }
    mLastFrameTime = now;
    mHasLastFrameTime = true;

    float targetProg = 0.06f;
    bool completed = false;
    {
        std::lock_guard<std::mutex> lock(mStatusMutex);
        // Gentle asymptotic creep within the current milestone bucket so progress never feels frozen.
        if (!mBootCompleted && mTargetProgress < mCreepCeiling) {
            mTargetProgress += (mCreepCeiling - mTargetProgress) * (1.0f - std::exp(-0.22f * dt));
        }
        targetProg = mTargetProgress;
        completed = mBootCompleted;
    }

    // Critically damped spring for smooth S-curve progress transitions without sudden jumps.
    const float omega = completed ? 9.0f : 3.8f;
    const float x = mDisplayProgress - targetProg;
    const float expTerm = std::exp(-omega * dt);
    const float newX = (x + (mProgressVelocity + omega * x) * dt) * expTerm;
    mProgressVelocity = (mProgressVelocity - (mProgressVelocity + omega * x) * omega * dt) * expTerm;
    mDisplayProgress = std::clamp(targetProg + newX, 0.0f, 1.0f);

    // Flatten wave smoothly to a straight line when boot reaches completion.
    const float targetAmpFactor = (completed || mDisplayProgress > 0.97f) ? 0.0f : 1.0f;
    mWaveAmpFactor += (targetAmpFactor - mWaveAmpFactor) * (1.0f - std::exp(-7.0f * dt));
    mWavePhase += dt * 4.4f;
    if (mWavePhase > 628.31853f) mWavePhase -= 628.31853f;

    const bool hudVisible = mVisible.load(std::memory_order_relaxed);
    const float targetExpand = hudVisible ? 1.0f : 0.0f;
    mBarExpandFactor += (targetExpand - mBarExpandFactor) * (1.0f - std::exp(-10.0f * dt));

    if (hudVisible != mLastFooterHudVisible) {
        mLastFooterHudVisible = hudVisible;
        mFooterDirty.store(true, std::memory_order_relaxed);
    }

    glBindTexture(GL_TEXTURE_2D, mFooterTexture);
    if (mFooterDirty.exchange(false, std::memory_order_relaxed)) {
        rebuildFooterBitmap(hudVisible);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, mTexWidth, mFooterHeight, GL_RGBA,
                        GL_UNSIGNED_BYTE, mFooterPixels.data());
    }

    if (prevScissor) glDisable(GL_SCISSOR_TEST);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

    // Compute native display layout for M3E wavy progress bar and footer strip.
    const float scaleX = static_cast<float>(displayWidth) / static_cast<float>(mTexWidth);
    const float scaleY = static_cast<float>(displayHeight) / static_cast<float>(mTexHeight);
    const float shortSide = static_cast<float>(std::min(displayWidth, displayHeight));

    const float padXPx = static_cast<float>(mPaddingX) * scaleX;
    const float footerHPx = static_cast<float>(mFooterHeight) * scaleY;
    const float compactBottomPx = std::max(56.0f, shortSide * 0.075f);
    const float expandedBottomPx = static_cast<float>(mPaddingBottom) * scaleY;
    const float footerBottomPx =
            compactBottomPx + (expandedBottomPx - compactBottomPx) * mBarExpandFactor;
    const float footerTopPx = static_cast<float>(displayHeight) - footerBottomPx - footerHPx;

    const float compactBarW = shortSide * 0.42f;
    const float expandedBarW = std::max(compactBarW, static_cast<float>(displayWidth) - padXPx * 2.0f);
    const float barW = compactBarW + (expandedBarW - compactBarW) * mBarExpandFactor;
    const float barX0 = (static_cast<float>(displayWidth) - barW) * 0.5f;
    const float barX1 = barX0 + barW;
    const float barCy = footerTopPx - std::max(18.0f, shortSide * 0.022f);

    const float thicknessPx = std::clamp(shortSide * 0.0075f, 6.0f, 11.0f);
    const float ampPx = std::clamp(shortSide * 0.0056f, 4.5f, 8.0f) * mWaveAmpFactor;
    const float wavelengthPx = std::clamp(shortSide * 0.048f, 42.0f, 68.0f);

    drawWavyProgress(displayWidth, displayHeight, barX0, barX1, barCy, mDisplayProgress,
                     mWavePhase, ampPx, thicknessPx, wavelengthPx);

    // Draw centered footer strip below the wavy progress bar.
    const float ndcYTop = 1.0f - (footerTopPx / static_cast<float>(displayHeight)) * 2.0f;
    const float ndcYBot =
            1.0f - ((footerTopPx + footerHPx) / static_cast<float>(displayHeight)) * 2.0f;
    const GLfloat footerVerts[] = {
        -1.0f, ndcYBot,
         1.0f, ndcYBot,
        -1.0f, ndcYTop,
         1.0f, ndcYTop,
    };
    static const GLfloat kUvs[] = {
        0.0f, 1.0f,
        1.0f, 1.0f,
        0.0f, 0.0f,
        1.0f, 0.0f,
    };

    glBindTexture(GL_TEXTURE_2D, mFooterTexture);
    glUseProgram(mTexProgram);
    glUniform1i(mTexSamplerLoc, 0);
    glEnableVertexAttribArray(mTexPosLoc);
    glEnableVertexAttribArray(mTexUvLoc);
    glVertexAttribPointer(mTexPosLoc, 2, GL_FLOAT, GL_FALSE, 0, footerVerts);
    glVertexAttribPointer(mTexUvLoc, 2, GL_FLOAT, GL_FALSE, 0, kUvs);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(mTexPosLoc);
    glDisableVertexAttribArray(mTexUvLoc);

    if (!prevBlend) glDisable(GL_BLEND);
    if (prevScissor) glEnable(GL_SCISSOR_TEST);
    glUseProgram(prevProgram);
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
    glActiveTexture(static_cast<GLenum>(prevActiveTex));
}

void UwUBootLogHud::fillRect(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y,
                             int w, int h, uint32_t rgba) {
    const int x0 = std::max(0, x);
    const int y0 = std::max(0, y);
    const int x1 = std::min(bufW, x + w);
    const int y1 = std::min(bufH, y + h);
    if (x0 >= x1 || y0 >= y1) return;
    for (int py = y0; py < y1; ++py) {
        uint32_t* row = buf.data() + static_cast<size_t>(py) * static_cast<size_t>(bufW);
        std::fill(row + x0, row + x1, rgba);
    }
}

void UwUBootLogHud::fillRoundRect(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y,
                                  int w, int h, int radius, uint32_t rgba) {
    if (w <= 0 || h <= 0) return;
    const int r = std::min(radius, std::min(w, h) / 2);
    const int x0 = std::max(0, x);
    const int y0 = std::max(0, y);
    const int x1 = std::min(bufW, x + w);
    const int y1 = std::min(bufH, y + h);
    const uint8_t cr = static_cast<uint8_t>(rgba & 0xFFu);
    const uint8_t cg = static_cast<uint8_t>((rgba >> 8) & 0xFFu);
    const uint8_t cb = static_cast<uint8_t>((rgba >> 16) & 0xFFu);
    const int r2 = r * r;

    for (int py = y0; py < y1; ++py) {
        const int dyTop = (y + r) - py;
        const int dyBot = py - (y + h - 1 - r);
        const int dy = (dyTop > 0) ? dyTop : ((dyBot > 0) ? dyBot : 0);
        for (int px = x0; px < x1; ++px) {
            const int dxLeft = (x + r) - px;
            const int dxRight = px - (x + w - 1 - r);
            const int dx = (dxLeft > 0) ? dxLeft : ((dxRight > 0) ? dxRight : 0);
            if (dx == 0 || dy == 0 || (dx * dx + dy * dy <= r2)) {
                blendPixel(buf, bufW, bufH, px, py, cr, cg, cb, 255);
            }
        }
    }
}

void UwUBootLogHud::rebuildTerminalBitmap() {
    if (mTerminal == nullptr) return;

    const uint32_t bg = packRgba(8, 9, 12, 255);
    const uint32_t headerBg = packRgba(16, 19, 26, 255);
    const uint32_t borderCol = packRgba(44, 48, 60, 255);
    std::fill(mLogPixels.begin(), mLogPixels.end(), bg);

    const int kbH = std::clamp(mTexHeight * 33 / 100, 320, 780);
    const int kbTopY = std::max(160, mTexHeight - kbH - 12);
    const int headerTopY = mPaddingTop;
    const int headerBotY = headerTopY + mFooterFont.lineHeight + 16;
    mTermHeaderBottomY.store(headerBotY, std::memory_order_relaxed);
    mTermBottomY.store(kbTopY - 8, std::memory_order_relaxed);

    mTerminal->layoutKeyboard(mTexWidth, kbTopY, mTexHeight - 8);
    const int termCols = std::max(24, (mTexWidth - mPaddingX * 2) / std::max(8, mBodyFont.cellWidth));
    const int termRows =
            std::max(8, (kbTopY - headerBotY - 16) / std::max(14, mBodyFont.lineHeight));
    mTerminal->resize(termRows, termCols);

    // Header bar
    fillRect(mLogPixels, mTexWidth, mTexHeight, 0, 0, mTexWidth, headerBotY, headerBg);
    fillRect(mLogPixels, mTexWidth, mTexHeight, 0, headerBotY - 2, mTexWidth, 2, borderCol);

    static constexpr const char kBrand[] = "uwuAOSP";
    static const uint32_t kBrandColors[7] = {
        packRgba(141, 227, 253, 255),
        packRgba(146, 216, 252, 255),
        packRgba(151, 206, 251, 255),
        packRgba(155, 195, 251, 255),
        packRgba(166, 203, 252, 255),
        packRgba(177, 211, 252, 255),
        packRgba(188, 219, 253, 255),
    };
    const int headerBaseY = headerTopY + mFooterFont.ascender;
    for (int i = 0; i < 7; ++i) {
        drawChar(mLogPixels, mTexWidth, mTexHeight, mFooterFont,
                 mPaddingX + i * mFooterFont.cellWidth, headerBaseY, kBrand[i], kBrandColors[i]);
    }

    bool bootReady = false;
    {
        std::lock_guard<std::mutex> lock(mStatusMutex);
        bootReady = mBootCompleted;
    }
    const std::string titleSuffix =
            bootReady ? " Terminal [BOOT READY - exit]" : " Terminal";
    const uint32_t titleColor =
            bootReady ? packRgba(166, 227, 161, 255) : packRgba(165, 185, 210, 255);
    const int maxTitleChars =
            std::max(1, (mTexWidth - mPaddingX * 2 - 110) / mFooterFont.cellWidth - 7);
    drawString(mLogPixels, mTexWidth, mTexHeight, mFooterFont,
               mPaddingX + 7 * mFooterFont.cellWidth, headerBaseY, titleSuffix, titleColor,
               maxTitleChars);

    // Top-right close button [X]
    const int closeW = 76;
    const int closeH = mFooterFont.lineHeight + 6;
    const int closeX = mTexWidth - mPaddingX - closeW;
    const int closeY = headerTopY - 3;
    fillRoundRect(mLogPixels, mTexWidth, mTexHeight, closeX, closeY, closeW, closeH, 10,
                  packRgba(44, 34, 42, 255));
    drawString(mLogPixels, mTexWidth, mTexHeight, mFooterFont,
               closeX + (closeW - 3 * mFooterFont.cellWidth) / 2, headerBaseY, "[X]",
               packRgba(243, 139, 168, 255), 3);

    // Terminal output grid
    std::vector<std::vector<UwUBootTerminal::Cell>> lines;
    int curRow = -1;
    int curCol = -1;
    int scrollOff = 0;
    mTerminal->snapshotScreen(lines, &curRow, &curCol, &scrollOff);
    (void)scrollOff;

    const int gridTopY = headerBotY + 8;
    for (int r = 0; r < static_cast<int>(lines.size()); ++r) {
        const int rowTopY = gridTopY + r * mBodyFont.lineHeight;
        const int baselineY = rowTopY + mBodyFont.ascender;
        const auto& row = lines[static_cast<size_t>(r)];
        const int cols = std::min(termCols, static_cast<int>(row.size()));
        for (int c = 0; c < cols; ++c) {
            const auto& cell = row[static_cast<size_t>(c)];
            const int cellX = mPaddingX + c * mBodyFont.cellWidth;
            if ((cell.bg >> 24) != 0) {
                fillRect(mLogPixels, mTexWidth, mTexHeight, cellX, rowTopY, mBodyFont.cellWidth,
                         mBodyFont.lineHeight, cell.bg);
            }
            if (cell.ch != ' ') {
                drawChar(mLogPixels, mTexWidth, mTexHeight, mBodyFont, cellX, baselineY, cell.ch,
                         cell.fg);
            }
        }
    }

    // Cursor block
    if (curRow >= 0 && curRow < termRows && curCol >= 0 && curCol < termCols) {
        const int cx = mPaddingX + curCol * mBodyFont.cellWidth;
        const int cy = gridTopY + curRow * mBodyFont.lineHeight;
        fillRect(mLogPixels, mTexWidth, mTexHeight, cx, cy, mBodyFont.cellWidth,
                 mBodyFont.lineHeight, packRgba(141, 227, 253, 255));
    }

    // Virtual keyboard panel
    fillRect(mLogPixels, mTexWidth, mTexHeight, 0, kbTopY - 4, mTexWidth, 2, borderCol);
    fillRect(mLogPixels, mTexWidth, mTexHeight, 0, kbTopY - 2, mTexWidth,
             mTexHeight - (kbTopY - 2), packRgba(14, 16, 22, 255));

    std::vector<UwUBootTerminal::KeyRect> keys;
    int pressedIdx = -1;
    mTerminal->snapshotKeys(keys, &pressedIdx);
    for (size_t i = 0; i < keys.size(); ++i) {
        const auto& k = keys[i];
        uint32_t keyBg = k.isSpecial ? packRgba(32, 37, 48, 255) : packRgba(24, 27, 36, 255);
        uint32_t keyFg = k.isSpecial ? packRgba(175, 195, 220, 255) : packRgba(230, 235, 245, 255);
        if (k.isAccent) {
            keyBg = packRgba(42, 66, 92, 255);
            keyFg = packRgba(141, 227, 253, 255);
        }
        if (static_cast<int>(i) == pressedIdx) {
            keyBg = packRgba(141, 227, 253, 255);
            keyFg = packRgba(10, 14, 22, 255);
        }
        fillRoundRect(mLogPixels, mTexWidth, mTexHeight, k.x, k.y, k.w, k.h, 10, keyBg);

        const FontSet& kf = (k.label.size() > 2) ? mBodyFont : mFooterFont;
        const int labelW = static_cast<int>(k.label.size()) * kf.cellWidth;
        const int lx = k.x + std::max(2, (k.w - labelW) / 2);
        const int ly = k.y + (k.h - kf.lineHeight) / 2 + kf.ascender;
        drawString(mLogPixels, mTexWidth, mTexHeight, kf, lx, ly, k.label, keyFg,
                   static_cast<int>(k.label.size()));
    }
}

void UwUBootLogHud::drawTerminal(int displayWidth, int displayHeight) {
    if (!mTerminalActive.load(std::memory_order_relaxed)) return;
    if (displayWidth <= 0 || displayHeight <= 0) return;

    GLint prevActiveTex = GL_TEXTURE0;
    GLint prevTex = 0;
    GLint prevProgram = 0;
    glGetIntegerv(GL_ACTIVE_TEXTURE, &prevActiveTex);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex);
    glGetIntegerv(GL_CURRENT_PROGRAM, &prevProgram);
    const GLboolean prevScissor = glIsEnabled(GL_SCISSOR_TEST);
    const GLboolean prevBlend = glIsEnabled(GL_BLEND);

    if (!ensureGlReady()) {
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
        glActiveTexture(static_cast<GLenum>(prevActiveTex));
        return;
    }

    ensureMetrics(displayWidth, displayHeight);
    ensureLogTexture();

    glBindTexture(GL_TEXTURE_2D, mLogTexture);
    if (mTermDirty.exchange(false, std::memory_order_relaxed)) {
        rebuildTerminalBitmap();
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, mTexWidth, mTexHeight, GL_RGBA,
                        GL_UNSIGNED_BYTE, mLogPixels.data());
    }

    static const GLfloat kVerts[] = {
        -1.0f, -1.0f,
         1.0f, -1.0f,
        -1.0f,  1.0f,
         1.0f,  1.0f,
    };
    static const GLfloat kUvs[] = {
        0.0f, 1.0f,
        1.0f, 1.0f,
        0.0f, 0.0f,
        1.0f, 0.0f,
    };

    if (prevScissor) glDisable(GL_SCISSOR_TEST);
    if (prevBlend) glDisable(GL_BLEND);

    glUseProgram(mTexProgram);
    glUniform1i(mTexSamplerLoc, 0);
    glEnableVertexAttribArray(mTexPosLoc);
    glEnableVertexAttribArray(mTexUvLoc);
    glVertexAttribPointer(mTexPosLoc, 2, GL_FLOAT, GL_FALSE, 0, kVerts);
    glVertexAttribPointer(mTexUvLoc, 2, GL_FLOAT, GL_FALSE, 0, kUvs);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(mTexPosLoc);
    glDisableVertexAttribArray(mTexUvLoc);

    if (prevBlend) glEnable(GL_BLEND);
    if (prevScissor) glEnable(GL_SCISSOR_TEST);
    glUseProgram(prevProgram);
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
    glActiveTexture(static_cast<GLenum>(prevActiveTex));
}

} // namespace android
