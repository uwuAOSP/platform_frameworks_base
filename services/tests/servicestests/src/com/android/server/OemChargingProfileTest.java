/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.res.Resources;
import android.hardware.health.HealthInfo;
import android.testing.AndroidTestingRunner;

import androidx.test.filters.SmallTest;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** Boundary tests for the XML {@code oem_charge.conf} parser. */
@SmallTest
@RunWith(AndroidTestingRunner.class)
public class OemChargingProfileTest {
    private static HealthInfo health(long currentUa, long voltageUv) {
        HealthInfo info = new HealthInfo();
        info.maxChargingCurrentMicroamps = currentUa;
        info.maxChargingVoltageMicrovolts = voltageUv;
        return info;
    }

    private static OemChargingProfile profile(String conf, String[] display, String[] sources) {
        Context context = mock(Context.class);
        Resources res = mock(Resources.class);
        when(context.getResources()).thenReturn(res);
        when(res.getStringArray(com.android.internal.R.array.oem_charge_sources))
                .thenReturn(sources == null ? new String[0] : sources);
        when(res.getStringArray(com.android.internal.R.array.oem_charge_display))
                .thenReturn(display == null ? new String[0] : display);
        return new OemChargingProfile(context, conf);
    }

    @Test
    public void xmlCommentAndEscapedQuote() {
        String conf = "<oem-charge>\n"
                + "  <!-- trailing comment -->\n"
                + "  <tier name=\"T\" fast=\"true\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        String[] display = {"T=100W \"Turbo\" #1"};
        OemChargingProfile.Result r = profile(conf, display, null)
                .evaluate(health(5000000, 9000000));
        assertThat(r).isNotNull();
        assertThat(r.tier).isEqualTo(1);
        assertThat(r.label).isEqualTo("100W \"Turbo\" #1");
        assertThat(r.fast).isTrue();
    }

    @Test
    public void missingConditionAttributesDropsTier() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"EMPTY\">\n"
                + "    <condition source=\"\" operator=\"greater_than\" value=\"0\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        assertThat(profile(conf, null, null)
                .evaluate(health(5000000, 9000000))).isNull();
    }

    @Test
    public void invalidOperatorDropsTier() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"BAD\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"gt\" value=\"0\" />\n"
                + "  </tier>\n"
                + "  <tier name=\"GOOD\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        OemChargingProfile.Result r = profile(conf, new String[] {"GOOD=good"}, null)
                .evaluate(health(5000000, 9000000));
        assertThat(r).isNotNull();
        assertThat(r.tier).isEqualTo(1);
        assertThat(r.label).isEqualTo("good");
    }

    @Test
    public void andConditionsAndFirstMatchWins() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"A\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "    <condition source=\"@max_charging_mv\" operator=\"equal_to\""
                + "        value=\"9999\" />\n"
                + "  </tier>\n"
                + "  <tier name=\"B\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "    <condition source=\"@max_charging_mv\" operator=\"equal_to\""
                + "        value=\"9000\" />\n"
                + "  </tier>\n"
                + "  <tier name=\"C\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        OemChargingProfile.Result r = profile(conf,
                new String[] {"A=A", "B=B", "C=C"}, null)
                .evaluate(health(1000000, 9000000));
        assertThat(r).isNotNull();
        assertThat(r.tier).isEqualTo(2);
        assertThat(r.label).isEqualTo("B");
    }

    @Test
    public void explicitFastFalse() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"SLOW\" fast=\"false\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"less_than\""
                + "        value=\"5000000\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        OemChargingProfile.Result r = profile(conf,
                new String[] {"SLOW=慢速充电"}, null)
                .evaluate(health(1000000, 4000000));
        assertThat(r).isNotNull();
        assertThat(r.label).isEqualTo("慢速充电");
        assertThat(r.fast).isFalse();
    }

    @Test
    public void inOperatorAndMappedSource() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"MATCH\">\n"
                + "    <condition source=\"mv\" operator=\"in\""
                + "        value=\"5000 | 9000 | 12000\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        String[] sources = {"mv=@max_charging_mv"};
        String[] display = {"MATCH=matched"};
        assertThat(profile(conf, display, sources)
                .evaluate(health(1000000, 9000000)).label).isEqualTo("matched");
        assertThat(profile(conf, display, sources)
                .evaluate(health(1000000, 7000000))).isNull();
    }

    @Test
    public void numericOperatorsAtBoundaries() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"LOW\" fast=\"false\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"less_or_equal\""
                + "        value=\"4500000\" />\n"
                + "  </tier>\n"
                + "  <tier name=\"MID\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_or_equal\""
                + "        value=\"4500001\" />\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"not_equal_to\""
                + "        value=\"9000000\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        String[] display = {"LOW=low", "MID=mid"};
        assertThat(profile(conf, display, null)
                .evaluate(health(1000000, 4500000)).label).isEqualTo("low");
        assertThat(profile(conf, display, null)
                .evaluate(health(1000000, 5000000)).label).isEqualTo("mid");
        assertThat(profile(conf, display, null)
                .evaluate(health(1000000, 9000000))).isNull();
    }

    @Test
    public void malformedXmlIsIgnored() {
        String conf = "<oem-charge>\n"
                + "  <tier name=\"BROKEN\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\"\n";
        assertThat(profile(conf, null, null)
                .evaluate(health(5000000, 9000000))).isNull();
    }

    @Test
    public void resourceReloadPicksUpOverlay() {
        Context context = mock(Context.class);
        Resources res = mock(Resources.class);
        when(context.getResources()).thenReturn(res);
        when(res.getStringArray(com.android.internal.R.array.oem_charge_sources))
                .thenReturn(new String[] {"mv=@max_charging_mv"});
        when(res.getStringArray(com.android.internal.R.array.oem_charge_display))
                .thenReturn(new String[] {"SLOW=\u6b63\u5728\u5145\u7535"});
        String empty = "<oem-charge />\n";
        String overlay = "<oem-charge>\n"
                + "  <tier name=\"SLOW\" fast=\"false\">\n"
                + "    <condition source=\"mv\" operator=\"equal_to\" value=\"5000\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        when(res.openRawResource(com.android.internal.R.raw.oem_charge))
                .thenReturn(new ByteArrayInputStream(empty.getBytes(StandardCharsets.UTF_8)),
                        new ByteArrayInputStream(overlay.getBytes(StandardCharsets.UTF_8)));
        OemChargingProfile p = new OemChargingProfile(context);
        assertThat(p.evaluate(health(1000000, 5000000))).isNull();
        OemChargingProfile.Result r = p.evaluate(health(1000000, 5000000));
        assertThat(r).isNotNull();
        assertThat(r.tier).isEqualTo(1);
        assertThat(r.label).isEqualTo("\u6b63\u5728\u5145\u7535");
        assertThat(r.fast).isFalse();
    }

    @Test
    public void unknownTagsIgnoredWithoutChangingOrder() {
        String conf = "<oem-charge>\n"
                + "  <meta>ignored</meta>\n"
                + "  <tier name=\"A\">\n"
                + "    <condition source=\"@max_charging_uw\" operator=\"greater_than\""
                + "        value=\"0\" />\n"
                + "  </tier>\n"
                + "</oem-charge>\n";
        OemChargingProfile.Result r = profile(conf, new String[] {"A=A"}, null)
                .evaluate(health(1000000, 4000000));
        assertThat(r).isNotNull();
        assertThat(r.tier).isEqualTo(1);
        assertThat(r.label).isEqualTo("A");
    }
}
