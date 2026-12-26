package app.sugarwear

import app.sugarlicious.complications.ApexGlucoseRangeSource
import app.sugarlicious.complications.ComplicationGraphGuideSource
import app.sugarlicious.model.CgmRangeClass
import app.sugarlicious.uishared.WatchfaceGraphRangeInk

@dagger.hilt.android.HiltAndroidApp
class SugarWearApplication :
    android.app.Application(),
    ApexGlucoseRangeSource,
    ComplicationGraphGuideSource {
    override fun graphGuideThresholds(now: Long) = cgmGraphAlarmGuides(CgmAlarmSettingsStore.readActive(this, now))

    override fun compactGraphInk(): WatchfaceGraphRangeInk {
        val palette = CgmAppearanceStore(this).load()
        return WatchfaceGraphRangeInk.compact(
            low = palette.argb(CgmAppearanceRole.GRAPH_DOT_LOW),
            high = palette.argb(CgmAppearanceRole.GRAPH_DOT_HIGH),
        )
    }

    override fun apexGlucoseRange(valueMgDl: Double, now: Long): CgmRangeClass? {
        val alarms = CgmAlarmSettingsStore.readActive(this, now)
        val low = alarms.ruleFor(SugarWearAlarmType.LOW).thresholdMgDl
        val high = alarms.ruleFor(SugarWearAlarmType.HIGH).thresholdMgDl
        if (!valueMgDl.isFinite() || low >= high) return null
        return when {
            valueMgDl <= low -> CgmRangeClass.LOW
            valueMgDl >= high -> CgmRangeClass.HIGH
            else -> CgmRangeClass.IN_RANGE
        }
    }

    override fun onCreate() {
        super.onCreate()
        app.sugarlicious.uishared.ProductMigrationLifecycle
            .requireReady(this)
    }
}
