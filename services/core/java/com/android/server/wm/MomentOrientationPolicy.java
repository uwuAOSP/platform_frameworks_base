/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static android.content.res.Configuration.ORIENTATION_LANDSCAPE;
import static android.content.res.Configuration.ORIENTATION_PORTRAIT;

import android.content.pm.ActivityInfo;
import android.graphics.Rect;

/** Resolves content orientation independently of the physical display's orientation authority. */
final class MomentOrientationPolicy {
    private MomentOrientationPolicy() {}

    static int resolve(ActivityRecord activity, Rect currentBounds, int displayOrientation) {
        if (activity == null) {
            return resolve(0, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                    currentBounds, displayOrientation);
        }
        // Read the activity's raw requested orientation first so large-screen universal
        // resizability cannot clear fixed portrait requests into UNSPECIFIED.
        final int rawRequested = activity.getRequestedOrientation();
        final int rawConfigOrientation = activity.getRequestedConfigurationOrientation(
                false /* forDisplay */, rawRequested);
        if (rawConfigOrientation == ORIENTATION_LANDSCAPE
                || rawConfigOrientation == ORIENTATION_PORTRAIT) {
            return resolve(rawConfigOrientation, rawRequested, currentBounds, displayOrientation);
        }
        return resolve(activity.getRequestedConfigurationOrientation(),
                activity.getOverrideOrientation(), currentBounds, displayOrientation);
    }

    static int resolve(int requestedConfigurationOrientation, int requestedOrientation,
            Rect currentBounds, int displayOrientation) {
        if (requestedConfigurationOrientation == ORIENTATION_LANDSCAPE
                || requestedConfigurationOrientation == ORIENTATION_PORTRAIT) {
            return requestedConfigurationOrientation;
        }
        switch (requestedOrientation) {
            case ActivityInfo.SCREEN_ORIENTATION_USER:
            case ActivityInfo.SCREEN_ORIENTATION_FULL_USER:
            case ActivityInfo.SCREEN_ORIENTATION_SENSOR:
            case ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR:
                // Flexible requests default to portrait 9:16 rather than following a landscape
                // display or tablet desktop into a wide floating window.
                return ORIENTATION_PORTRAIT;
            default:
                // UNSPECIFIED and BEHIND retain an existing Moment task's content orientation
                // so a temporary SDK page does not silently turn a landscape task upright.
                if (!currentBounds.isEmpty()) {
                    return currentBounds.width() > currentBounds.height()
                            ? ORIENTATION_LANDSCAPE : ORIENTATION_PORTRAIT;
                }
                return ORIENTATION_PORTRAIT;
        }
    }
}
