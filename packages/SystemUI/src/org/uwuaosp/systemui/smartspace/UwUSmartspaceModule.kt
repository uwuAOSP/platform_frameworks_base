/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.systemui.smartspace

import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.flags.FeatureFlags
import com.android.systemui.plugins.BcSmartspaceConfigPlugin
import com.android.systemui.plugins.BcSmartspaceDataPlugin
import com.android.systemui.smartspace.config.BcSmartspaceConfigProvider
import com.android.systemui.smartspace.dagger.SmartspaceModule
import dagger.Module
import dagger.Provides
import javax.inject.Named

@Module
object UwUSmartspaceModule {

    @Provides
    @SysUISingleton
    fun provideBcSmartspaceConfigPlugin(featureFlags: FeatureFlags): BcSmartspaceConfigPlugin =
        BcSmartspaceConfigProvider(featureFlags)

    @Provides
    @SysUISingleton
    fun provideBcSmartspaceDataPlugin(): BcSmartspaceDataPlugin = UwUSmartspaceDataProvider()

    @Provides
    @SysUISingleton
    @Named(SmartspaceModule.DATE_SMARTSPACE_DATA_PLUGIN)
    fun provideDateSmartspaceDataPlugin(): BcSmartspaceDataPlugin =
        UwUDateSmartspaceDataProvider()

    @Provides
    @SysUISingleton
    @Named(SmartspaceModule.WEATHER_SMARTSPACE_DATA_PLUGIN)
    fun provideWeatherSmartspaceDataPlugin(): BcSmartspaceDataPlugin =
        UwUWeatherSmartspaceDataProvider()

    @Provides
    @SysUISingleton
    @Named(SmartspaceModule.DREAM_SMARTSPACE_DATA_PLUGIN)
    fun provideDreamBcSmartspaceDataPlugin(): BcSmartspaceDataPlugin =
        UwUSmartspaceDataProvider()

    @Provides
    @SysUISingleton
    @Named(SmartspaceModule.DREAM_WEATHER_SMARTSPACE_DATA_PLUGIN)
    fun provideDreamWeatherSmartspaceDataPlugin(): BcSmartspaceDataPlugin =
        UwUWeatherSmartspaceDataProvider()

    @Provides
    @SysUISingleton
    @Named(SmartspaceModule.GLANCEABLE_HUB_SMARTSPACE_DATA_PLUGIN)
    fun provideGlanceableHubBcSmartspaceDataPlugin(): BcSmartspaceDataPlugin =
        UwUSmartspaceDataProvider()
}
