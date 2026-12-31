/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#ifndef ANDROID_UWU_BOOT_LOG_HUD_H
#define ANDROID_UWU_BOOT_LOG_HUD_H

#include <GLES2/gl2.h>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "UwUBootTerminal.h"

namespace android {

class UwUBootLogHud {
public:
    UwUBootLogHud();
    ~UwUBootLogHud();

    void start();
    void stop();
    bool isVisible() const { return mVisible.load(std::memory_order_relaxed); }
    bool isTerminalActive() const { return mTerminalActive.load(std::memory_order_relaxed); }
    void onBootExiting();

    // Draw fullscreen log background (call before BootAnimation frame when visible).
    void drawBackground(int displayWidth, int displayHeight);
    // Draw M3E wavy progress bar and centered bottom status/footer (call after BootAnimation frame).
    void drawOverlay(int displayWidth, int displayHeight);
    // Draw fullscreen interactive terminal + virtual keyboard when terminal mode is active.
    void drawTerminal(int displayWidth, int displayHeight);

private:
    enum class FilterMode : int {
        kWarnAndAbove = 0,
        kErrorAndAbove = 1,
        kInfoAndAbove = 2,
        kAll = 3,
        kCount = 4,
    };

    struct LogLine {
        uint8_t priority;
        bool isCrash;
        std::string text;
    };

    struct Glyph {
        int width = 0;
        int height = 0;
        int bearingX = 0;
        int bearingY = 0;
        int advance = 0;
        std::vector<uint8_t> bitmap;
    };

    struct FontSet {
        int pixelSize = 0;
        int cellWidth = kFallbackCharW * kFallbackScale;
        int lineHeight = (kFallbackCharH + 2) * kFallbackScale;
        int ascender = kFallbackCharH * kFallbackScale;
        bool hasVectorFont = false;
        std::array<Glyph, 95> glyphs;
    };

    void keyWatcherLoop();
    void logReaderLoop();
    void appendLine(uint8_t priority, bool isCrash, const std::string& text);
    void updateBootMilestone(const std::string& tag, const std::string& body);
    void advanceMilestone(float targetProgress, float creepCeiling, const std::string& statusText);
    void pollBootProperties();
    bool matchesFilter(const LogLine& line, FilterMode mode) const;
    const char* filterLabel(FilterMode mode) const;

    bool ensureGlReady();
    void ensureMetrics(int displayWidth, int displayHeight);
    void ensureLogTexture();
    void ensureFooterTexture();
    void loadFontSet(FontSet& font, int pixelSize);

    void rebuildLogBitmap();
    void rebuildFooterBitmap(bool hudVisible);
    void rebuildTerminalBitmap();
    void enterTerminal();
    void exitTerminal();
    void setTouchGrab(bool grab);
    void handlePhysicalKey(int code, bool shift, bool ctrl);
    void fillRect(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y, int w, int h,
                  uint32_t rgba);
    void fillRoundRect(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y, int w, int h,
                       int radius, uint32_t rgba);
    void drawWavyProgress(int displayWidth, int displayHeight, float x0Px, float x1Px, float cyPx,
                          float progress, float phase, float ampPx, float thicknessPx,
                          float wavelengthPx);

    void blendPixel(std::vector<uint32_t>& buf, int bufW, int bufH, int x, int y,
                    uint8_t r, uint8_t g, uint8_t b, uint8_t alpha);
    void drawChar(std::vector<uint32_t>& buf, int bufW, int bufH, const FontSet& font,
                  int x, int baselineY, char c, uint32_t rgba);
    void drawString(std::vector<uint32_t>& buf, int bufW, int bufH, const FontSet& font,
                    int x, int baselineY, const std::string& s, uint32_t rgba, int maxChars);

    static constexpr size_t kMaxStoredLines = 1024;
    static constexpr int kFallbackCharW = 8;
    static constexpr int kFallbackCharH = 8;
    static constexpr int kFallbackScale = 2;

    std::atomic<bool> mRunning{false};
    std::atomic<bool> mVisible{false};
    std::atomic<bool> mTerminalActive{false};
    std::atomic<bool> mLogDirty{true};
    std::atomic<bool> mFooterDirty{true};
    std::atomic<bool> mTermDirty{true};
    std::atomic<int> mFilterMode{static_cast<int>(FilterMode::kWarnAndAbove)};

    std::mutex mTouchFdsMutex;
    std::vector<int> mTouchFds;
    bool mTouchGrabbed = false;
    std::unique_ptr<UwUBootTerminal> mTerminal;
    std::atomic<int> mTexWidthAtomic{1080};
    std::atomic<int> mTexHeightAtomic{2375};
    std::atomic<int> mTermHeaderBottomY{120};
    std::atomic<int> mTermBottomY{1500};

    std::thread mKeyThread;
    std::thread mLogThread;

    std::mutex mLinesMutex;
    std::deque<LogLine> mLines;

    std::mutex mStatusMutex;
    float mTargetProgress = 0.06f;
    float mCreepCeiling = 0.12f;
    int mStartedServiceCount = 0;
    bool mZygoteSeen = false;
    bool mBootCompleted = false;
    std::string mStatusText = "Initializing display...";

    // Smooth animation state (GL thread only).
    float mDisplayProgress = 0.02f;
    float mProgressVelocity = 0.0f;
    float mWaveAmpFactor = 1.0f;
    float mBarExpandFactor = 0.0f;
    float mWavePhase = 0.0f;
    bool mLastFooterHudVisible = false;
    bool mHasLastFrameTime = false;
    std::chrono::steady_clock::time_point mLastFrameTime;

    bool mGlInitialized = false;
    bool mGlFailed = false;
    GLuint mTexProgram = 0;
    GLint mTexPosLoc = -1;
    GLint mTexUvLoc = -1;
    GLint mTexSamplerLoc = -1;

    GLuint mWavyProgram = 0;
    GLint mWavyPosLoc = -1;
    GLint mWavyUvLoc = -1;
    GLint mWavyResLoc = -1;
    GLint mWavyProgressLoc = -1;
    GLint mWavyPhaseLoc = -1;
    GLint mWavyAmpLoc = -1;
    GLint mWavyThicknessLoc = -1;
    GLint mWavyWavelengthLoc = -1;

    GLuint mLogTexture = 0;
    GLuint mFooterTexture = 0;
    bool mLogTexAllocated = false;
    bool mFooterTexAllocated = false;

    int mDisplayWidth = 0;
    int mDisplayHeight = 0;
    int mTexWidth = 0;
    int mTexHeight = 0;
    int mFooterHeight = 0;
    int mPaddingX = 24;
    int mPaddingTop = 64;
    int mPaddingBottom = 14;
    FontSet mBodyFont;
    FontSet mFooterFont;

    std::vector<uint32_t> mLogPixels;
    std::vector<uint32_t> mFooterPixels;
};

} // namespace android

#endif // ANDROID_UWU_BOOT_LOG_HUD_H
