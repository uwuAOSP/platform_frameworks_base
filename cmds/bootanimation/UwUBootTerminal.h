/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#ifndef ANDROID_UWU_BOOT_TERMINAL_H
#define ANDROID_UWU_BOOT_TERMINAL_H

#include <atomic>
#include <cstdint>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

namespace android {

class UwUBootTerminal {
public:
    struct Cell {
        char ch = ' ';
        uint32_t fg = 0xFFF2E9E6u; // packed RGBA
        uint32_t bg = 0x00000000u; // alpha == 0 means default background
        bool bold = false;
    };

    struct KeyRect {
        int x = 0;
        int y = 0;
        int w = 0;
        int h = 0;
        std::string label;
        std::string value;
        bool isSpecial = false;
        bool isAccent = false;
    };

    UwUBootTerminal();
    ~UwUBootTerminal();

    bool start(int rows, int cols, std::function<void()> onOutput,
               std::function<void()> onExit);
    void stop();
    bool isRunning() const { return mRunning.load(std::memory_order_relaxed); }

    void resize(int rows, int cols);
    void writeInput(std::string_view bytes);

    // Build keyboard layout for the given texture dimensions and keyboard top Y.
    void layoutKeyboard(int texW, int kbTopY, int kbBottomY);
    void snapshotKeys(std::vector<KeyRect>& outKeys, int* outPressed);

    // Touch handling in texture coordinates. Returns true if state/UI changed.
    // Returns false for exit request via outExitRequested.
    bool onTouchDown(int tx, int ty, int headerBottomY, int termBottomY, bool* outExitRequested);
    bool onTouchMove(int tx, int ty);
    bool onTouchUp(int tx, int ty);

    // Snapshot visible terminal lines (accounting for scrollback offset) + cursor position.
    void snapshotScreen(std::vector<std::vector<Cell>>& outLines, int* outCursorRow,
                        int* outCursorCol, int* outScrollOffset);

    void scrollBy(int deltaLines);

private:
    enum class ParseState {
        kNormal,
        kEsc,
        kCsi,
        kOsc,
    };

    void readerLoop();
    void feedLocked(const char* data, size_t len);
    void putCharLocked(char c);
    void newLineLocked();
    void handleCsiLocked(char finalChar);
    void applySgrLocked(const std::vector<int>& params);
    void ensureGridLocked();

    void handleVirtualKey(const KeyRect& key);
    void rebuildKeyLayout();

    static constexpr size_t kMaxScrollback = 512;

    std::atomic<bool> mRunning{false};
    int mMasterFd = -1;
    pid_t mChildPid = -1;
    std::thread mReaderThread;
    std::function<void()> mOnOutput;
    std::function<void()> mOnExit;

    std::mutex mMutex;
    int mRows = 24;
    int mCols = 60;
    int mCursorRow = 0;
    int mCursorCol = 0;
    int mScrollOffset = 0;
    std::vector<std::vector<Cell>> mScreen;
    std::deque<std::vector<Cell>> mScrollback;

    ParseState mParseState = ParseState::kNormal;
    std::string mCsiBuf;
    uint32_t mCurFg = 0xFFF2E9E6u;
    uint32_t mCurBg = 0x00000000u;
    bool mCurBold = false;
    bool mCurReverse = false;

    // Virtual keyboard state (UI / input thread protected by mKbMutex).
    std::mutex mKbMutex;
    int mKbTexW = 0;
    int mKbTopY = 0;
    int mKbBottomY = 0;
    bool mShiftActive = false;
    bool mCtrlActive = false;
    bool mSymbolsActive = false;
    int mPressedKey = -1;
    bool mDraggingTerm = false;
    int mDragLastY = 0;
    int mDragAccumY = 0;
    std::vector<KeyRect> mKeys;
};

} // namespace android

#endif // ANDROID_UWU_BOOT_TERMINAL_H
