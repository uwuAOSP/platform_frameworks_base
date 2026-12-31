/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.annotation.NonNull;
import android.os.Environment;
import android.util.ArrayMap;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.Xml;

import com.android.modules.utils.TypedXmlPullParser;
import com.android.modules.utils.TypedXmlSerializer;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.TreeSet;

/**
 * Per-user atomic XML persistence for Background Manager v2, isolated from v1 Settings.Secure keys.
 */
final class BgmPolicyStore {
    private static final String FILE_NAME = "uwu_bgm2_policy.xml";
    private static final String TAG_ROOT = "uwu-bgm2-policy";
    private static final String TAG_APP = "app";
    private static final String ATTR_VERSION = "version";
    private static final String ATTR_KEEP_TASK_ON_SWIPE = "keep_task_on_swipe";
    private static final String ATTR_PACKAGE = "pkg";
    private static final String ATTR_BG_MODE = "bg";
    private static final String ATTR_START_MODE = "start";
    private static final int SCHEMA_VERSION = 1;

    static final class UserPolicy {
        final ArrayMap<String, Integer> bgModes = new ArrayMap<>();
        final ArrayMap<String, Integer> startModes = new ArrayMap<>();
        boolean keepTaskOnSwipe;
    }

    private AtomicFile getFileForUser(int userId) {
        final File dir = Environment.getDataSystemDeDirectory(userId);
        return new AtomicFile(new File(dir, FILE_NAME));
    }

    @NonNull
    UserPolicy load(int userId) {
        final UserPolicy policy = new UserPolicy();
        final AtomicFile file = getFileForUser(userId);
        if (!file.exists()) {
            return policy;
        }
        try (FileInputStream in = file.openRead()) {
            final TypedXmlPullParser parser = Xml.resolvePullParser(in);
            int type;
            while ((type = parser.next()) != XmlPullParser.END_DOCUMENT) {
                if (type != XmlPullParser.START_TAG) {
                    continue;
                }
                final String tag = parser.getName();
                if (TAG_ROOT.equals(tag)) {
                    policy.keepTaskOnSwipe = parser.getAttributeBoolean(
                            null, ATTR_KEEP_TASK_ON_SWIPE, false);
                } else if (TAG_APP.equals(tag)) {
                    final String pkg = parser.getAttributeValue(null, ATTR_PACKAGE);
                    if (pkg == null || pkg.isEmpty()) {
                        continue;
                    }
                    final int bg = BgmConfig.normalizeBgMode(
                            parser.getAttributeInt(null, ATTR_BG_MODE, BgmConfig.BG_MODE_SMART));
                    final int start = BgmConfig.normalizeStartMode(
                            parser.getAttributeInt(null, ATTR_START_MODE,
                                    BgmConfig.START_MODE_SMART));
                    if (bg != BgmConfig.BG_MODE_SMART) {
                        policy.bgModes.put(pkg, bg);
                    }
                    if (start != BgmConfig.START_MODE_SMART) {
                        policy.startModes.put(pkg, start);
                    }
                }
            }
        } catch (Exception e) {
            Slog.w(BgmConfig.TAG, "Failed to load policy for user=" + userId, e);
        }
        return policy;
    }

    boolean save(int userId, @NonNull UserPolicy policy) {
        final AtomicFile file = getFileForUser(userId);
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            final TypedXmlSerializer serializer = Xml.resolveSerializer(out);
            serializer.startDocument(null, true);
            serializer.startTag(null, TAG_ROOT);
            serializer.attributeInt(null, ATTR_VERSION, SCHEMA_VERSION);
            serializer.attributeBoolean(null, ATTR_KEEP_TASK_ON_SWIPE, policy.keepTaskOnSwipe);

            final TreeSet<String> allPackages = new TreeSet<>();
            allPackages.addAll(policy.bgModes.keySet());
            allPackages.addAll(policy.startModes.keySet());
            for (String pkg : allPackages) {
                final int bg = policy.bgModes.getOrDefault(pkg, BgmConfig.BG_MODE_SMART);
                final int start = policy.startModes.getOrDefault(pkg, BgmConfig.START_MODE_SMART);
                if (bg == BgmConfig.BG_MODE_SMART && start == BgmConfig.START_MODE_SMART) {
                    continue;
                }
                serializer.startTag(null, TAG_APP);
                serializer.attribute(null, ATTR_PACKAGE, pkg);
                if (bg != BgmConfig.BG_MODE_SMART) {
                    serializer.attributeInt(null, ATTR_BG_MODE, bg);
                }
                if (start != BgmConfig.START_MODE_SMART) {
                    serializer.attributeInt(null, ATTR_START_MODE, start);
                }
                serializer.endTag(null, TAG_APP);
            }
            serializer.endTag(null, TAG_ROOT);
            serializer.endDocument();
            file.finishWrite(out);
            return true;
        } catch (IOException e) {
            Slog.e(BgmConfig.TAG, "Failed to save policy for user=" + userId, e);
            if (out != null) {
                file.failWrite(out);
            }
            return false;
        }
    }

    void deleteUser(int userId) {
        final AtomicFile file = getFileForUser(userId);
        if (file.exists()) {
            file.delete();
        }
    }
}
