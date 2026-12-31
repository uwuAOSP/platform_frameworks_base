/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#ifndef ANDROID_UWU_BOOT_FONT_H
#define ANDROID_UWU_BOOT_FONT_H

#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace android {

struct BootFontGlyph {
    int width = 0;
    int height = 0;
    int bearingX = 0;
    int bearingY = 0;
    int advance = 0;
    std::vector<uint8_t> bitmap;
};

struct BootFontData {
    int cellWidth = 0;
    int lineHeight = 0;
    int ascender = 0;
    std::array<BootFontGlyph, 95> glyphs;
};

bool loadBootFontAsciiGlyphs(const char* const* fontPaths, size_t numPaths, int pixelSize,
                             BootFontData* out);

} // namespace android

#endif // ANDROID_UWU_BOOT_FONT_H
