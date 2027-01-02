package com.android.server;

import android.content.Context;
import android.content.res.Resources;
import android.hardware.health.HealthInfo;
import android.os.FileUtils;
import android.util.Slog;
import android.util.Xml;

import com.android.internal.util.ParseUtils;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Configurable charging tiers from framework-res raw {@code oem_charge.conf} (XML).
 * {@code <tier>} elements are evaluated in document order; first match wins
 * (tier = 1-based order). All {@code <condition>} children of a tier are AND'ed.
 * A condition compares a source (sysfs path, {@code @} virtual source, or a short
 * name mapped by {@code oem_charge_sources}) with {@code value} using
 * {@code operator}: equal_to, not_equal_to, greater_than, greater_or_equal,
 * less_than, less_or_equal, in ('|'-separated string alternatives).
 */
final class OemChargingProfile {
    private static final String TAG = "OemChargingProfile";

    static final class Result {
        final int tier;
        final String label;
        final boolean fast;

        Result(int tier, String label, boolean fast) {
            this.tier = tier;
            this.label = label;
            this.fast = fast;
        }
    }

    private static final class Condition {
        final String source;
        final String operator;
        final String value;

        Condition(String source, String operator, String value) {
            this.source = source;
            this.operator = operator;
            this.value = value;
        }
    }

    private static final class Tier {
        final List<Condition> conditions = new ArrayList<>();
        String name;
        boolean fast = true;
    }

    private final Context mContext;
    private final boolean mUseResources;
    private final List<Tier> mTiers = new ArrayList<>();
    private final Map<String, String> mSources = new HashMap<>();
    private boolean mLoggedLoad;

    OemChargingProfile(Context context) {
        this(context, null);
    }

    /** Parses an inline XML config for tests; {@code null} reads the raw resource. */
    OemChargingProfile(Context context, String config) {
        mContext = context;
        mUseResources = (config == null);
        if (mUseResources) {
            reload();
        } else {
            parse(new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)));
        }
    }

    /** Reloads the device profile from resources, picking up RRO changes. */
    void reload() {
        if (!mUseResources) {
            return;
        }
        final int oldTiers = mTiers.size();
        final int oldSources = mSources.size();
        mTiers.clear();
        mSources.clear();
        loadSources();
        try (InputStream is = mContext.getResources().openRawResource(
                com.android.internal.R.raw.oem_charge)) {
            parse(is);
        } catch (Resources.NotFoundException e) {
            // No device profile; keep AOSP behavior.
        }
        if (!mLoggedLoad || mTiers.size() != oldTiers || mSources.size() != oldSources) {
            mLoggedLoad = true;
            Slog.i(TAG, "Loaded " + mTiers.size() + " charging tiers and "
                    + mSources.size() + " sources");
        }
    }

    private void loadSources() {
        for (String entry : mContext.getResources().getStringArray(
                com.android.internal.R.array.oem_charge_sources)) {
            int eq = entry.indexOf('=');
            if (eq > 0) {
                mSources.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
            }
        }
    }

    Result evaluate(HealthInfo info) {
        // Static RROs may not be applied when BatteryService is constructed; re-read
        // resources on each evaluation so device overlays take effect once available.
        reload();
        for (int i = 0; i < mTiers.size(); i++) {
            Tier t = mTiers.get(i);
            boolean hit = true;
            for (Condition c : t.conditions) {
                if (!match(c, info)) {
                    hit = false;
                    break;
                }
            }
            if (hit) {
                return new Result(i + 1, label(t.name), t.fast);
            }
        }
        return null;
    }

    private void parse(InputStream is) {
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(is, StandardCharsets.UTF_8.name());
            for (int type = p.next(); type != XmlPullParser.END_DOCUMENT; type = p.next()) {
                if (type == XmlPullParser.START_TAG && "tier".equals(p.getName())) {
                    mTiers.add(readTier(p));
                }
            }
        } catch (XmlPullParserException | IOException e) {
            Slog.w(TAG, "Failed to parse oem_charge.conf", e);
        }
        mTiers.removeIf(OemChargingProfile::invalid);
    }

    private static Tier readTier(XmlPullParser p)
            throws XmlPullParserException, IOException {
        Tier t = new Tier();
        t.name = trimToNull(p.getAttributeValue(null, "name"));
        String fast = p.getAttributeValue(null, "fast");
        if (fast != null) {
            t.fast = ParseUtils.parseBoolean(fast.trim(), true);
        }
        int depth = p.getDepth();
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.getDepth() <= depth) {
                break;
            }
            if (p.getEventType() == XmlPullParser.START_TAG
                    && "condition".equals(p.getName())) {
                String source = trimToNull(p.getAttributeValue(null, "source"));
                String operator = trimToNull(p.getAttributeValue(null, "operator"));
                String value = trimToNull(p.getAttributeValue(null, "value"));
                if (source != null && operator != null && value != null) {
                    t.conditions.add(new Condition(source, operator, value));
                } else {
                    Slog.w(TAG, "Ignoring condition missing source/operator/value");
                }
            }
        }
        return t;
    }

    private static boolean invalid(Tier t) {
        if (t.conditions.isEmpty()) {
            return true;
        }
        for (Condition c : t.conditions) {
            if (!validOperator(c.operator)) {
                Slog.w(TAG, "Invalid operator '" + c.operator + "'");
                return true;
            }
        }
        return false;
    }

    private static boolean validOperator(String op) {
        switch (op) {
            case "equal_to":
            case "not_equal_to":
            case "greater_than":
            case "greater_or_equal":
            case "less_than":
            case "less_or_equal":
            case "in":
                return true;
            default:
                return false;
        }
    }

    private boolean match(Condition c, HealthInfo info) {
        String raw = read(c.source, info);
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        String rhs = c.value;
        switch (c.operator) {
            case "equal_to":
                return value.equals(rhs);
            case "not_equal_to":
                return !value.equals(rhs);
            case "in":
                for (String alt : rhs.split("\\|")) {
                    if (value.equals(alt.trim())) {
                        return true;
                    }
                }
                return false;
            default:
                break;
        }
        long lhsNum;
        long rhsNum;
        try {
            lhsNum = Long.parseLong(value);
            rhsNum = Long.parseLong(rhs);
        } catch (NumberFormatException e) {
            Slog.w(TAG, "Non-numeric value for " + c.operator + ": " + value + " / " + rhs);
            return false;
        }
        switch (c.operator) {
            case "greater_than":
                return lhsNum > rhsNum;
            case "greater_or_equal":
                return lhsNum >= rhsNum;
            case "less_than":
                return lhsNum < rhsNum;
            case "less_or_equal":
                return lhsNum <= rhsNum;
            default:
                return false;
        }
    }

    private String read(String src, HealthInfo info) {
        String resolved = mSources.get(src);
        if (resolved != null) {
            src = resolved;
        }
        if (src.startsWith("@")) {
            switch (src) {
                case "@max_charging_current_uA":
                    return Long.toString(info.maxChargingCurrentMicroamps);
                case "@max_charging_uw":
                    return Long.toString(info.maxChargingCurrentMicroamps
                            * info.maxChargingVoltageMicrovolts / 1_000_000);
                case "@max_charging_mv":
                    return Long.toString(info.maxChargingVoltageMicrovolts / 1000);
                default:
                    Slog.w(TAG, "Unknown virtual source " + src);
                    return null;
            }
        }
        if (!src.startsWith("/")) {
            Slog.w(TAG, "Unknown source " + src);
            return null;
        }
        try {
            return FileUtils.readTextFile(new File(src), 1024, null).trim();
        } catch (IOException e) {
            Slog.w(TAG, "Failed to read " + src + ": " + e.getMessage());
            return null;
        }
    }

    private String label(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        for (String entry : mContext.getResources().getStringArray(
                com.android.internal.R.array.oem_charge_display)) {
            int eq = entry.indexOf('=');
            if (eq > 0 && name.equals(entry.substring(0, eq).trim())) {
                String text = entry.substring(eq + 1).trim();
                return text.isEmpty() ? null : text;
            }
        }
        Slog.w(TAG, "Missing display mapping for " + name);
        return null;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
