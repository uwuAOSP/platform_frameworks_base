/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "UwUBootTerminal"

#include "UwUBootTerminal.h"

#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <cctype>
#include <cstring>

namespace android {

namespace {

inline uint32_t packRgba(uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
    return (static_cast<uint32_t>(a) << 24) |
           (static_cast<uint32_t>(b) << 16) |
           (static_cast<uint32_t>(g) << 8) |
           static_cast<uint32_t>(r);
}

constexpr uint32_t kDefaultFg = (255u << 24) | (242u << 16) | (233u << 8) | 230u;

// Curated uwuAOSP / Catppuccin dark ANSI 16-color palette (matching Recovery Terminal).
const std::array<uint32_t, 16> kAnsiPalette = {{
    packRgba(40, 44, 56, 255),     // 0: Black
    packRgba(243, 139, 168, 255),  // 1: Red
    packRgba(166, 227, 161, 255),  // 2: Green
    packRgba(249, 226, 175, 255),  // 3: Yellow
    packRgba(137, 180, 250, 255),  // 4: Blue
    packRgba(203, 166, 247, 255),  // 5: Magenta
    packRgba(141, 227, 253, 255),  // 6: Cyan (uwuAOSP accent)
    packRgba(205, 214, 244, 255),  // 7: White
    packRgba(108, 112, 134, 255),  // 8: Bright Black
    packRgba(255, 160, 185, 255),  // 9: Bright Red
    packRgba(184, 240, 180, 255),  // 10: Bright Green
    packRgba(255, 238, 194, 255),  // 11: Bright Yellow
    packRgba(164, 200, 255, 255),  // 12: Bright Blue
    packRgba(221, 190, 255, 255),  // 13: Bright Magenta
    packRgba(172, 238, 255, 255),  // 14: Bright Cyan
    packRgba(245, 247, 255, 255),  // 15: Bright White
}};

uint32_t ansi256Color(int idx) {
    if (idx < 0) idx = 0;
    if (idx < 16) return kAnsiPalette[static_cast<size_t>(idx)];
    if (idx < 232) {
        const int n = idx - 16;
        const int r = (n / 36) % 6;
        const int g = (n / 6) % 6;
        const int b = n % 6;
        auto comp = [](int v) -> uint8_t {
            return v == 0 ? 0 : static_cast<uint8_t>(55 + v * 40);
        };
        return packRgba(comp(r), comp(g), comp(b), 255);
    }
    const uint8_t gray = static_cast<uint8_t>(8 + std::min(23, idx - 232) * 10);
    return packRgba(gray, gray, gray, 255);
}

const char* findShellPath() {
    static constexpr const char* kCandidates[] = {
        "/system/bin/sh",
        "/sbin/sh",
        "/bin/sh",
    };
    for (const char* p : kCandidates) {
        if (access(p, X_OK) == 0) return p;
    }
    return "/system/bin/sh";
}

} // namespace

UwUBootTerminal::UwUBootTerminal() {
    mCurFg = kDefaultFg;
    ensureGridLocked();
}

UwUBootTerminal::~UwUBootTerminal() {
    stop();
}

void UwUBootTerminal::ensureGridLocked() {
    mRows = std::max(4, mRows);
    mCols = std::max(16, mCols);
    mScreen.resize(static_cast<size_t>(mRows));
    for (auto& row : mScreen) {
        row.resize(static_cast<size_t>(mCols), Cell{' ', kDefaultFg, 0, false});
    }
    mCursorRow = std::clamp(mCursorRow, 0, mRows - 1);
    mCursorCol = std::clamp(mCursorCol, 0, mCols - 1);
}

bool UwUBootTerminal::start(int rows, int cols, std::function<void()> onOutput,
                            std::function<void()> onExit) {
    stop();

    {
        std::lock_guard<std::mutex> lock(mMutex);
        mRows = std::max(4, rows);
        mCols = std::max(16, cols);
        mCursorRow = 0;
        mCursorCol = 0;
        mScrollOffset = 0;
        mScrollback.clear();
        mScreen.clear();
        mParseState = ParseState::kNormal;
        mCsiBuf.clear();
        mCurFg = kDefaultFg;
        mCurBg = 0;
        mCurBold = false;
        mCurReverse = false;
        ensureGridLocked();
    }

    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) return false;
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        close(master);
        return false;
    }
    const char* slaveName = ptsname(master);
    if (slaveName == nullptr) {
        close(master);
        return false;
    }
    fcntl(master, F_SETFD, FD_CLOEXEC);

    struct winsize ws {};
    ws.ws_row = static_cast<unsigned short>(mRows);
    ws.ws_col = static_cast<unsigned short>(mCols);
    ioctl(master, TIOCSWINSZ, &ws);

    pid_t pid = fork();
    if (pid < 0) {
        close(master);
        return false;
    }

    if (pid == 0) {
        setsid();
        int slave = open(slaveName, O_RDWR);
        if (slave < 0) _exit(127);
        ioctl(slave, TIOCSCTTY, 0);
        ioctl(slave, TIOCSWINSZ, &ws);

        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);

        setenv("TERM", "xterm-256color", 1);
        setenv("ENV", "/dev/null", 1);
        setenv("HOME", "/data/local/tmp", 1);
        // Clean uwuAOSP ice-blue prompt with mksh \x01 delimiters for accurate line editing.
        setenv("PS1",
               "\x01\r\x01\x1b[1;38;2;141;227;253m\x01uwu"
               "\x01\x1b[0;38;2;166;203;252m\x01@boot "
               "\x01\x1b[38;2;188;219;253m\x01$PWD"
               "\x01\x1b[0;38;2;141;227;253m\x01 $ \x01\x1b[0m\x01",
               1);

        const char* shell = findShellPath();
        execl(shell, shell, "-i", nullptr);
        _exit(127);
    }

    mMasterFd = master;
    mChildPid = pid;
    mOnOutput = std::move(onOutput);
    mOnExit = std::move(onExit);
    mRunning.store(true, std::memory_order_relaxed);

    mReaderThread = std::thread(&UwUBootTerminal::readerLoop, this);
    return true;
}

void UwUBootTerminal::stop() {
    const bool wasRunning = mRunning.exchange(false, std::memory_order_relaxed);
    if (mChildPid > 0) {
        kill(mChildPid, SIGHUP);
    }
    if (mMasterFd >= 0) {
        close(mMasterFd);
        mMasterFd = -1;
    }
    if (mReaderThread.joinable()) {
        mReaderThread.join();
    }
    if (mChildPid > 0) {
        int status = 0;
        if (waitpid(mChildPid, &status, WNOHANG) == 0) {
            kill(mChildPid, SIGKILL);
            waitpid(mChildPid, &status, 0);
        }
        mChildPid = -1;
    }
    (void)wasRunning;
}

void UwUBootTerminal::readerLoop() {
    char buf[1024];
    while (mRunning.load(std::memory_order_relaxed)) {
        const ssize_t n = read(mMasterFd, buf, sizeof(buf));
        if (n <= 0) break;
        {
            std::lock_guard<std::mutex> lock(mMutex);
            feedLocked(buf, static_cast<size_t>(n));
        }
        if (mOnOutput) mOnOutput();
    }
    const bool naturalExit = mRunning.exchange(false, std::memory_order_relaxed);
    if (naturalExit && mOnExit) {
        mOnExit();
    }
}

void UwUBootTerminal::resize(int rows, int cols) {
    rows = std::max(4, rows);
    cols = std::max(16, cols);
    {
        std::lock_guard<std::mutex> lock(mMutex);
        if (rows == mRows && cols == mCols) return;
        mRows = rows;
        mCols = cols;
        ensureGridLocked();
    }
    if (mMasterFd >= 0) {
        struct winsize ws {};
        ws.ws_row = static_cast<unsigned short>(rows);
        ws.ws_col = static_cast<unsigned short>(cols);
        ioctl(mMasterFd, TIOCSWINSZ, &ws);
    }
}

void UwUBootTerminal::writeInput(std::string_view bytes) {
    if (mMasterFd < 0 || bytes.empty()) return;
    {
        std::lock_guard<std::mutex> lock(mMutex);
        mScrollOffset = 0;
    }
    const char* p = bytes.data();
    size_t remaining = bytes.size();
    while (remaining > 0) {
        const ssize_t n = write(mMasterFd, p, remaining);
        if (n <= 0) break;
        p += n;
        remaining -= static_cast<size_t>(n);
    }
}

void UwUBootTerminal::newLineLocked() {
    if (mCursorRow + 1 < mRows) {
        ++mCursorRow;
        return;
    }
    if (!mScreen.empty()) {
        mScrollback.push_back(std::move(mScreen.front()));
        if (mScrollback.size() > kMaxScrollback) {
            mScrollback.pop_front();
        }
        mScreen.erase(mScreen.begin());
        mScreen.emplace_back(static_cast<size_t>(mCols), Cell{' ', kDefaultFg, 0, false});
    }
}

void UwUBootTerminal::putCharLocked(char c) {
    if (mCursorCol >= mCols) {
        mCursorCol = 0;
        newLineLocked();
    }
    Cell cell;
    cell.ch = c;
    cell.fg = mCurReverse ? (mCurBg ? mCurBg : packRgba(8, 9, 12, 255)) : mCurFg;
    cell.bg = mCurReverse ? mCurFg : mCurBg;
    cell.bold = mCurBold;
    mScreen[static_cast<size_t>(mCursorRow)][static_cast<size_t>(mCursorCol)] = cell;
    ++mCursorCol;
}

void UwUBootTerminal::applySgrLocked(const std::vector<int>& params) {
    if (params.empty()) {
        mCurFg = kDefaultFg;
        mCurBg = 0;
        mCurBold = false;
        mCurReverse = false;
        return;
    }
    for (size_t i = 0; i < params.size(); ++i) {
        const int p = params[i];
        if (p == 0) {
            mCurFg = kDefaultFg;
            mCurBg = 0;
            mCurBold = false;
            mCurReverse = false;
        } else if (p == 1) {
            mCurBold = true;
        } else if (p == 22) {
            mCurBold = false;
        } else if (p == 7) {
            mCurReverse = true;
        } else if (p == 27) {
            mCurReverse = false;
        } else if (p >= 30 && p <= 37) {
            mCurFg = kAnsiPalette[static_cast<size_t>(p - 30 + (mCurBold ? 8 : 0))];
        } else if (p == 39) {
            mCurFg = kDefaultFg;
        } else if (p >= 40 && p <= 47) {
            mCurBg = kAnsiPalette[static_cast<size_t>(p - 40)];
        } else if (p == 49) {
            mCurBg = 0;
        } else if (p >= 90 && p <= 97) {
            mCurFg = kAnsiPalette[static_cast<size_t>(p - 90 + 8)];
        } else if (p >= 100 && p <= 107) {
            mCurBg = kAnsiPalette[static_cast<size_t>(p - 100 + 8)];
        } else if ((p == 38 || p == 48) && i + 1 < params.size()) {
            const bool isFg = (p == 38);
            const int mode = params[i + 1];
            if (mode == 5 && i + 2 < params.size()) {
                uint32_t col = ansi256Color(params[i + 2]);
                if (isFg) mCurFg = col; else mCurBg = col;
                i += 2;
            } else if (mode == 2 && i + 4 < params.size()) {
                uint8_t r = static_cast<uint8_t>(std::clamp(params[i + 2], 0, 255));
                uint8_t g = static_cast<uint8_t>(std::clamp(params[i + 3], 0, 255));
                uint8_t b = static_cast<uint8_t>(std::clamp(params[i + 4], 0, 255));
                uint32_t col = packRgba(r, g, b, 255);
                if (isFg) mCurFg = col; else mCurBg = col;
                i += 4;
            }
        }
    }
}

void UwUBootTerminal::handleCsiLocked(char finalChar) {
    std::vector<int> params;
    int cur = 0;
    bool hasDigits = false;
    for (char c : mCsiBuf) {
        if (c >= '0' && c <= '9') {
            cur = cur * 10 + (c - '0');
            hasDigits = true;
        } else if (c == ';') {
            params.push_back(hasDigits ? cur : 0);
            cur = 0;
            hasDigits = false;
        }
    }
    if (hasDigits || !params.empty()) {
        params.push_back(hasDigits ? cur : 0);
    }

    auto arg = [&](size_t idx, int defVal) -> int {
        return (idx < params.size() && params[idx] > 0) ? params[idx] : defVal;
    };

    switch (finalChar) {
        case 'm':
            applySgrLocked(params);
            break;
        case 'A':
            mCursorRow = std::max(0, mCursorRow - arg(0, 1));
            break;
        case 'B':
            mCursorRow = std::min(mRows - 1, mCursorRow + arg(0, 1));
            break;
        case 'C':
            mCursorCol = std::min(mCols - 1, mCursorCol + arg(0, 1));
            break;
        case 'D':
            mCursorCol = std::max(0, mCursorCol - arg(0, 1));
            break;
        case 'G':
            mCursorCol = std::clamp(arg(0, 1) - 1, 0, mCols - 1);
            break;
        case 'H':
        case 'f':
            mCursorRow = std::clamp(arg(0, 1) - 1, 0, mRows - 1);
            mCursorCol = std::clamp(arg(1, 1) - 1, 0, mCols - 1);
            break;
        case 'J': {
            const int mode = params.empty() ? 0 : params[0];
            if (mode == 2 || mode == 3) {
                for (auto& row : mScreen) {
                    std::fill(row.begin(), row.end(), Cell{' ', kDefaultFg, 0, false});
                }
                mCursorRow = 0;
                mCursorCol = 0;
            } else if (mode == 0) {
                auto& row = mScreen[static_cast<size_t>(mCursorRow)];
                for (int c = mCursorCol; c < mCols; ++c) {
                    row[static_cast<size_t>(c)] = Cell{' ', kDefaultFg, 0, false};
                }
                for (int r = mCursorRow + 1; r < mRows; ++r) {
                    std::fill(mScreen[static_cast<size_t>(r)].begin(),
                              mScreen[static_cast<size_t>(r)].end(),
                              Cell{' ', kDefaultFg, 0, false});
                }
            }
            break;
        }
        case 'K': {
            const int mode = params.empty() ? 0 : params[0];
            auto& row = mScreen[static_cast<size_t>(mCursorRow)];
            if (mode == 0) {
                for (int c = mCursorCol; c < mCols; ++c) {
                    row[static_cast<size_t>(c)] = Cell{' ', kDefaultFg, 0, false};
                }
            } else if (mode == 1) {
                for (int c = 0; c <= std::min(mCursorCol, mCols - 1); ++c) {
                    row[static_cast<size_t>(c)] = Cell{' ', kDefaultFg, 0, false};
                }
            } else if (mode == 2) {
                std::fill(row.begin(), row.end(), Cell{' ', kDefaultFg, 0, false});
            }
            break;
        }
        default:
            break;
    }
}

void UwUBootTerminal::feedLocked(const char* data, size_t len) {
    for (size_t i = 0; i < len; ++i) {
        const unsigned char uc = static_cast<unsigned char>(data[i]);
        const char c = static_cast<char>(uc);

        if (mParseState == ParseState::kNormal) {
            if (uc == 0x1B) {
                mParseState = ParseState::kEsc;
            } else if (c == '\r') {
                mCursorCol = 0;
            } else if (c == '\n') {
                newLineLocked();
            } else if (c == '\b') {
                if (mCursorCol > 0) --mCursorCol;
            } else if (c == '\t') {
                int nextTab = ((mCursorCol / 8) + 1) * 8;
                while (mCursorCol < std::min(nextTab, mCols)) {
                    putCharLocked(' ');
                }
            } else if (uc >= 32 && uc <= 126) {
                putCharLocked(c);
            }
        } else if (mParseState == ParseState::kEsc) {
            if (c == '[') {
                mParseState = ParseState::kCsi;
                mCsiBuf.clear();
            } else if (c == ']') {
                mParseState = ParseState::kOsc;
            } else {
                mParseState = ParseState::kNormal;
            }
        } else if (mParseState == ParseState::kCsi) {
            if (uc >= 0x40 && uc <= 0x7E) {
                handleCsiLocked(c);
                mParseState = ParseState::kNormal;
            } else if (mCsiBuf.size() < 64) {
                mCsiBuf.push_back(c);
            }
        } else if (mParseState == ParseState::kOsc) {
            if (uc == 0x07 || uc == 0x1B) {
                mParseState = ParseState::kNormal;
            }
        }
    }
}

void UwUBootTerminal::snapshotScreen(std::vector<std::vector<Cell>>& outLines, int* outCursorRow,
                                     int* outCursorCol, int* outScrollOffset) {
    std::lock_guard<std::mutex> lock(mMutex);
    const int maxScroll = static_cast<int>(mScrollback.size());
    mScrollOffset = std::clamp(mScrollOffset, 0, maxScroll);
    outLines.clear();
    outLines.reserve(static_cast<size_t>(mRows));

    const int total = static_cast<int>(mScrollback.size()) + mRows;
    const int startIdx = std::max(0, total - mRows - mScrollOffset);
    for (int i = 0; i < mRows; ++i) {
        const int idx = startIdx + i;
        if (idx < static_cast<int>(mScrollback.size())) {
            outLines.push_back(mScrollback[static_cast<size_t>(idx)]);
        } else {
            const int sIdx = idx - static_cast<int>(mScrollback.size());
            if (sIdx >= 0 && sIdx < mRows) {
                outLines.push_back(mScreen[static_cast<size_t>(sIdx)]);
            }
        }
    }
    if (outCursorRow) *outCursorRow = (mScrollOffset == 0) ? mCursorRow : -1;
    if (outCursorCol) *outCursorCol = (mScrollOffset == 0) ? mCursorCol : -1;
    if (outScrollOffset) *outScrollOffset = mScrollOffset;
}

void UwUBootTerminal::scrollBy(int deltaLines) {
    std::lock_guard<std::mutex> lock(mMutex);
    const int maxScroll = static_cast<int>(mScrollback.size());
    mScrollOffset = std::clamp(mScrollOffset + deltaLines, 0, maxScroll);
}

void UwUBootTerminal::layoutKeyboard(int texW, int kbTopY, int kbBottomY) {
    std::lock_guard<std::mutex> lock(mKbMutex);
    if (texW == mKbTexW && kbTopY == mKbTopY && kbBottomY == mKbBottomY && !mKeys.empty()) {
        return;
    }
    mKbTexW = texW;
    mKbTopY = kbTopY;
    mKbBottomY = kbBottomY;
    rebuildKeyLayout();
}

void UwUBootTerminal::snapshotKeys(std::vector<KeyRect>& outKeys, int* outPressed) {
    std::lock_guard<std::mutex> lock(mKbMutex);
    outKeys = mKeys;
    if (outPressed) *outPressed = mPressedKey;
}

void UwUBootTerminal::rebuildKeyLayout() {
    mKeys.clear();
    if (mKbTexW <= 0 || mKbBottomY <= mKbTopY) return;

    const int padX = std::max(8, mKbTexW / 70);
    const int gap = std::max(6, mKbTexW / 140);
    const int totalH = mKbBottomY - mKbTopY;
    const int rowCount = 5; // 1 terminal toolbar + 4 keyboard rows
    const int rowH = std::max(36, (totalH - gap * (rowCount + 1)) / rowCount);
    const int usableW = mKbTexW - padX * 2;

    auto addRow = [&](int rowIdx, const std::vector<std::pair<std::string, std::string>>& items,
                      const std::vector<float>& weights, bool specialRow) {
        const int y = mKbTopY + gap + rowIdx * (rowH + gap);
        float totalW = 0.0f;
        for (float w : weights) totalW += w;
        const int availW = usableW - gap * static_cast<int>(items.size() - 1);
        float curX = static_cast<float>(padX);
        for (size_t i = 0; i < items.size(); ++i) {
            const int kw = std::max(24, static_cast<int>(availW * (weights[i] / totalW)));
            KeyRect kr;
            kr.x = static_cast<int>(curX);
            kr.y = y;
            kr.w = kw;
            kr.h = rowH;
            kr.label = items[i].first;
            kr.value = items[i].second;
            kr.isSpecial = specialRow || kr.value.size() > 1;
            kr.isAccent = (kr.value == "ENTER") || (kr.value == "CTRL" && mCtrlActive) ||
                          (kr.value == "SHIFT" && mShiftActive);
            mKeys.push_back(std::move(kr));
            curX += static_cast<float>(kw + gap);
        }
    };

    // Row 0: Terminal shortcut toolbar
    addRow(0,
           {{"ESC", "ESC"}, {"TAB", "TAB"}, {"CTRL", "CTRL"}, {"/", "/"}, {"-", "-"},
            {"|", "|"}, {"UP", "UP"}, {"DN", "DN"}, {"LT", "LT"}, {"RT", "RT"}},
           {1.1f, 1.1f, 1.2f, 0.85f, 0.85f, 0.85f, 0.95f, 0.95f, 0.95f, 0.95f}, true);

    if (!mSymbolsActive) {
        const bool up = mShiftActive;
        auto makeChars = [&](const char* lower, const char* upper) {
            std::vector<std::pair<std::string, std::string>> v;
            std::vector<float> w;
            const char* src = up ? upper : lower;
            for (size_t i = 0; src[i] != '\0'; ++i) {
                std::string s(1, src[i]);
                v.push_back({s, s});
                w.push_back(1.0f);
            }
            return std::make_pair(v, w);
        };
        auto [r1, w1] = makeChars("qwertyuiop", "QWERTYUIOP");
        addRow(1, r1, w1, false);
        auto [r2, w2] = makeChars("asdfghjkl", "ASDFGHJKL");
        addRow(2, r2, w2, false);

        std::vector<std::pair<std::string, std::string>> r3 = {{"SHF", "SHIFT"}};
        std::vector<float> w3 = {1.45f};
        const char* row3 = up ? "ZXCVBNM" : "zxcvbnm";
        for (size_t i = 0; row3[i] != '\0'; ++i) {
            std::string s(1, row3[i]);
            r3.push_back({s, s});
            w3.push_back(1.0f);
        }
        r3.push_back({"DEL", "BKSP"});
        w3.push_back(1.45f);
        addRow(3, r3, w3, false);
    } else {
        auto makeSym = [](const char* chars) {
            std::vector<std::pair<std::string, std::string>> v;
            std::vector<float> w;
            for (size_t i = 0; chars[i] != '\0'; ++i) {
                std::string s(1, chars[i]);
                v.push_back({s, s});
                w.push_back(1.0f);
            }
            return std::make_pair(v, w);
        };
        auto [r1, w1] = makeSym("1234567890");
        addRow(1, r1, w1, false);
        auto [r2, w2] = makeSym("!@#$%^&*()");
        addRow(2, r2, w2, false);

        std::vector<std::pair<std::string, std::string>> r3 = {
            {"_", "_"}, {"=", "="}, {"+", "+"}, {"[", "["}, {"]", "]"},
            {":", ":"}, {"\"", "\""}, {"'", "'"}, {"DEL", "BKSP"}};
        std::vector<float> w3 = {1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.5f};
        addRow(3, r3, w3, false);
    }

    // Row 4: Mode switch, punctuation, space, enter
    addRow(4,
           {{mSymbolsActive ? "ABC" : "123", "SYM"},
            {".", "."},
            {"SPACE", "SPACE"},
            {"~", "~"},
            {"RET", "ENTER"}},
           {1.5f, 1.0f, 4.2f, 1.0f, 1.8f}, false);
}

void UwUBootTerminal::handleVirtualKey(const KeyRect& key) {
    if (key.value == "SHIFT") {
        mShiftActive = !mShiftActive;
        rebuildKeyLayout();
        return;
    }
    if (key.value == "CTRL") {
        mCtrlActive = !mCtrlActive;
        rebuildKeyLayout();
        return;
    }
    if (key.value == "SYM") {
        mSymbolsActive = !mSymbolsActive;
        mShiftActive = false;
        rebuildKeyLayout();
        return;
    }
    if (key.value == "ENTER") {
        writeInput("\r");
        return;
    }
    if (key.value == "BKSP") {
        writeInput("\x7f");
        return;
    }
    if (key.value == "SPACE") {
        writeInput(" ");
        return;
    }
    if (key.value == "TAB") {
        writeInput("\t");
        return;
    }
    if (key.value == "ESC") {
        writeInput("\x1b");
        return;
    }
    if (key.value == "UP") {
        writeInput("\x1b[A");
        return;
    }
    if (key.value == "DN") {
        writeInput("\x1b[B");
        return;
    }
    if (key.value == "RT") {
        writeInput("\x1b[C");
        return;
    }
    if (key.value == "LT") {
        writeInput("\x1b[D");
        return;
    }

    if (key.value.size() == 1) {
        char c = key.value[0];
        if (mCtrlActive) {
            char upper = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
            if (upper >= '@' && upper <= '_') {
                char ctrl = static_cast<char>(upper - '@');
                writeInput(std::string_view(&ctrl, 1));
            }
            mCtrlActive = false;
            rebuildKeyLayout();
        } else {
            writeInput(std::string_view(&c, 1));
            if (mShiftActive) {
                mShiftActive = false;
                rebuildKeyLayout();
            }
        }
    }
}

bool UwUBootTerminal::onTouchDown(int tx, int ty, int headerBottomY, int termBottomY,
                                  bool* outExitRequested) {
    if (outExitRequested) *outExitRequested = false;

    // Top-right close button region in header bar.
    if (ty <= headerBottomY && tx >= mKbTexW - 160) {
        if (outExitRequested) *outExitRequested = true;
        return true;
    }

    std::lock_guard<std::mutex> lock(mKbMutex);
    mPressedKey = -1;
    mDraggingTerm = false;

    if (ty >= mKbTopY && ty <= mKbBottomY) {
        for (size_t i = 0; i < mKeys.size(); ++i) {
            const auto& k = mKeys[i];
            if (tx >= k.x && tx <= k.x + k.w && ty >= k.y && ty <= k.y + k.h) {
                mPressedKey = static_cast<int>(i);
                return true;
            }
        }
        return false;
    }

    if (ty > headerBottomY && ty < termBottomY) {
        mDraggingTerm = true;
        mDragLastY = ty;
        mDragAccumY = 0;
        return false;
    }
    return false;
}

bool UwUBootTerminal::onTouchMove(int tx, int ty) {
    (void)tx;
    std::lock_guard<std::mutex> lock(mKbMutex);
    if (!mDraggingTerm) return false;
    const int dy = ty - mDragLastY;
    mDragLastY = ty;
    mDragAccumY += dy;
    const int step = 22;
    if (std::abs(mDragAccumY) >= step) {
        const int lines = mDragAccumY / step;
        mDragAccumY -= lines * step;
        scrollBy(lines);
        return true;
    }
    return false;
}

bool UwUBootTerminal::onTouchUp(int tx, int ty) {
    std::lock_guard<std::mutex> lock(mKbMutex);
    mDraggingTerm = false;
    if (mPressedKey < 0 || mPressedKey >= static_cast<int>(mKeys.size())) {
        mPressedKey = -1;
        return false;
    }
    const KeyRect key = mKeys[static_cast<size_t>(mPressedKey)];
    mPressedKey = -1;
    if (tx >= key.x - 16 && tx <= key.x + key.w + 16 &&
        ty >= key.y - 16 && ty <= key.y + key.h + 16) {
        handleVirtualKey(key);
    }
    return true;
}

} // namespace android
