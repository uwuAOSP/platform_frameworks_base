/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "UwUBootFont.h"

#include <ft2build.h>
#include FT_FREETYPE_H

#include <algorithm>
#include <cstring>

namespace android {

bool loadBootFontAsciiGlyphs(const char* const* fontPaths, size_t numPaths, int pixelSize,
                             BootFontData* out) {
    if (fontPaths == nullptr || numPaths == 0 || pixelSize <= 0 || out == nullptr) {
        return false;
    }

    FT_Library ft = nullptr;
    if (FT_Init_FreeType(&ft) != 0) {
        return false;
    }

    FT_Face face = nullptr;
    for (size_t i = 0; i < numPaths; ++i) {
        if (fontPaths[i] != nullptr && FT_New_Face(ft, fontPaths[i], 0, &face) == 0) {
            break;
        }
        face = nullptr;
    }

    if (face == nullptr) {
        FT_Done_FreeType(ft);
        return false;
    }

    FT_Set_Pixel_Sizes(face, 0, static_cast<FT_UInt>(pixelSize));

    int maxAdvance = 0;
    for (int ch = 32; ch <= 126; ++ch) {
        BootFontGlyph& g = out->glyphs[static_cast<size_t>(ch - 32)];
        g = BootFontGlyph{};
        if (FT_Load_Char(face, static_cast<FT_ULong>(ch), FT_LOAD_RENDER) != 0) {
            continue;
        }
        FT_GlyphSlot slot = face->glyph;
        g.width = static_cast<int>(slot->bitmap.width);
        g.height = static_cast<int>(slot->bitmap.rows);
        g.bearingX = slot->bitmap_left;
        g.bearingY = slot->bitmap_top;
        g.advance = static_cast<int>(slot->advance.x >> 6);
        if (g.advance > maxAdvance) maxAdvance = g.advance;

        if (g.width > 0 && g.height > 0 && slot->bitmap.buffer != nullptr) {
            g.bitmap.resize(static_cast<size_t>(g.width) * static_cast<size_t>(g.height));
            const int pitch = slot->bitmap.pitch;
            for (int row = 0; row < g.height; ++row) {
                const uint8_t* srcRow = slot->bitmap.buffer + row * pitch;
                std::memcpy(
                        g.bitmap.data() + static_cast<size_t>(row) * static_cast<size_t>(g.width),
                        srcRow, static_cast<size_t>(g.width));
            }
        }
    }

    out->cellWidth = maxAdvance > 0 ? maxAdvance : std::max(8, pixelSize * 6 / 10);
    const int asc = static_cast<int>(face->size->metrics.ascender >> 6);
    const int lineH = static_cast<int>(face->size->metrics.height >> 6);
    out->ascender = asc > 0 ? asc : pixelSize;
    out->lineHeight = std::max(lineH, pixelSize + 6);

    FT_Done_Face(face);
    FT_Done_FreeType(ft);
    return true;
}

} // namespace android
