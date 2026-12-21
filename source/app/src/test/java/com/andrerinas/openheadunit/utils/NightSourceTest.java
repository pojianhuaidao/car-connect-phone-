package com.andrerinas.openheadunit.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 「深色模式」八条来源路径的回归门禁。
 *
 * <p>钉的是<b>在车上会安静给出错答案</b>的那几条路径。它们的共同形态是：
 * 不崩、不报错，只是把「源取不到」当成「白天」。车机日志里被抓到的实证有两条：
 * <ul>
 *   <li>{@code CAR_SIGNAL key 'car_mode' not present; keeping previous state} —— 前装车没有
 *       {@code Settings.System.car_mode}，这一路等于恒白天；</li>
 *   <li>{@code 昼夜诊断：光照传感器 无} —— 这台车没有光照传感器，LIGHT_SENSOR 等于恒白天。</li>
 * </ul>
 *
 * <p>因此本测试的核心断言是：<b>取不到读数时 {@code known} 必须是 false</b>，
 * 而不是 {@code isNight=false}。调用点拿到 false 才知道要走退路（框架昼夜位）。
 */
public class NightSourceTest {

    private static NightSource.Raw raw() {
        return new NightSource.Raw();
    }

    // ---- 恒白天 / 恒夜间：任何机器都算得出来 ---------------------------------

    @Test
    public void constantModesAlwaysKnowTheAnswer() {
        NightSource.Result day = NightSource.decide(NightSource.MODE_DAY, raw());
        assertTrue(day.known);
        assertFalse(day.isNight);

        NightSource.Result night = NightSource.decide(NightSource.MODE_NIGHT, raw());
        assertTrue(night.known);
        assertTrue(night.isNight);
    }

    // ---- 自定义时段（含跨零点）-----------------------------------------------

    @Test
    public void manualTimeHandlesRolloverWindows() {
        NightSource.Raw r = raw();
        r.manualStart = 19 * 60;      // 19:00
        r.manualEnd = 7 * 60;         // 07:00
        r.nowMinutes = 22 * 60;
        assertTrue(NightSource.decide(NightSource.MODE_MANUAL_TIME, r).isNight);

        r.nowMinutes = 3 * 60;
        assertTrue("凌晨 03:00 落在 19:00-07:00 内", NightSource.decide(NightSource.MODE_MANUAL_TIME, r).isNight);

        r.nowMinutes = 12 * 60;
        NightSource.Result res = NightSource.decide(NightSource.MODE_MANUAL_TIME, r);
        assertTrue(res.known);
        assertFalse(res.isNight);
    }

    @Test
    public void manualWindowWithoutRollover() {
        assertTrue(NightSource.inWindow(13 * 60, 12 * 60, 14 * 60));
        assertFalse(NightSource.inWindow(11 * 60, 12 * 60, 14 * 60));
        // 起止相等：只有那一分钟
        assertTrue(NightSource.inWindow(12 * 60, 12 * 60, 12 * 60));
        assertFalse(NightSource.inWindow(12 * 60 + 1, 12 * 60, 12 * 60));
    }

    // ---- AUTO：没有经纬度就算不出来（写死坐标会偏几小时）--------------------

    @Test
    public void autoModeWithoutLocationIsNotTrusted() {
        NightSource.Raw r = raw();
        r.locationUsable = false;
        r.sunsetNight = false;          // 用写死坐标算出的"白天"
        NightSource.Result res = NightSource.decide(NightSource.MODE_AUTO, r);
        assertFalse("没有定位时必须报『算不出来』，由调用点退回框架昼夜位", res.known);
    }

    @Test
    public void autoModeWithLocationUsesSunriseSunset() {
        NightSource.Raw r = raw();
        r.locationUsable = true;
        r.sunsetNight = true;
        NightSource.Result res = NightSource.decide(NightSource.MODE_AUTO, r);
        assertTrue(res.known);
        assertTrue(res.isNight);
    }

    // ---- 光照传感器：没有读数 ≠ 白天 ----------------------------------------

    @Test
    public void lightSensorWithoutReadingIsNotTrusted() {
        // 车机实测「光照传感器 无」，这一路要是报白天，深色模式就永远不生效
        assertFalse(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, raw()).known);
    }

    @Test
    public void lightSensorUsesThresholdWithHysteresis() {
        NightSource.Raw r = raw();
        r.thresholdLux = 100;

        r.lux = 40f;
        assertTrue(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, r).isNight);

        r.lux = 200f;
        assertFalse(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, r).isNight);

        // 已经在夜间时用「阈值 + 10」才退出：105 Lux 仍然是夜间
        r.lux = 105f;
        r.lastNight = true;
        assertTrue(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, r).isNight);
        r.lastNight = false;
        assertFalse(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, r).isNight);
    }

    // ---- 屏幕亮度：读失败 ≠ 白天 --------------------------------------------

    @Test
    public void screenBrightnessWithoutReadingIsNotTrusted() {
        assertFalse(NightSource.decide(NightSource.MODE_SCREEN_BRIGHTNESS, raw()).known);
    }

    @Test
    public void screenBrightnessUsesThreshold() {
        NightSource.Raw r = raw();
        r.thresholdBrightness = 100;
        r.brightness = 30;
        assertTrue(NightSource.decide(NightSource.MODE_SCREEN_BRIGHTNESS, r).isNight);
        r.brightness = 200;
        assertFalse(NightSource.decide(NightSource.MODE_SCREEN_BRIGHTNESS, r).isNight);
    }

    // ---- 大灯 ILL+：本机没有 car_mode 就是算不出来 ---------------------------

    @Test
    public void carSignalWithoutCarModeKeyIsNotTrusted() {
        // 车机日志实证：CAR_SIGNAL key 'car_mode' not present → 旧实现保留上一个值（恒 false = 白天）
        NightSource.Raw r = raw();
        r.carMode = -1;
        assertFalse(NightSource.decide(NightSource.MODE_CAR_SIGNAL, r).known);
    }

    @Test
    public void carSignalMapsZeroToOne() {
        NightSource.Raw r = raw();
        r.carMode = 0;
        NightSource.Result day = NightSource.decide(NightSource.MODE_CAR_SIGNAL, r);
        assertTrue(day.known);
        assertFalse(day.isNight);

        r.carMode = 1;
        NightSource.Result night = NightSource.decide(NightSource.MODE_CAR_SIGNAL, r);
        assertTrue(night.known);
        assertTrue(night.isNight);
    }

    // ---- 按区域：判不出位置时不许当成"区域外" -------------------------------

    @Test
    public void locationModeWithoutFixIsNotTrusted() {
        assertFalse(NightSource.decide(NightSource.MODE_LOCATION, raw()).known);
    }

    @Test
    public void locationModeUsesResolvedValue() {
        NightSource.Raw r = raw();
        r.locationNight = true;
        assertTrue(NightSource.decide(NightSource.MODE_LOCATION, r).isNight);
        r.locationNight = false;
        assertFalse(NightSource.decide(NightSource.MODE_LOCATION, r).isNight);
    }

    // ---- 未知模式：算不出来，不许猜 -----------------------------------------

    @Test
    public void unknownModeIsNeverTrusted() {
        assertFalse(NightSource.decide(99, raw()).known);
        assertFalse(NightSource.decide(-1, raw()).known);
    }

    // ---- AppTheme → MODE 的映射：两个枚举的 value 只有前四项巧合相同 ----------

    @Test
    public void appThemeMappingIsExplicit() {
        // AppTheme: AUTOMATIC(0) CLEAR(1) DARK(2) EXTREME_DARK(3) AUTO_SUNRISE(4)
        //           MANUAL_TIME(5) LIGHT_SENSOR(6) SCREEN_BRIGHTNESS(7) CAR_SIGNAL(8) LOCATION(9)
        assertEquals(NightSource.APP_THEME_STATIC, NightSource.modeForAppTheme(0));
        assertEquals(NightSource.APP_THEME_STATIC, NightSource.modeForAppTheme(1));
        assertEquals(NightSource.APP_THEME_STATIC, NightSource.modeForAppTheme(2));
        assertEquals(NightSource.APP_THEME_STATIC, NightSource.modeForAppTheme(3));
        assertEquals(NightSource.MODE_AUTO, NightSource.modeForAppTheme(4));
        assertEquals(NightSource.MODE_MANUAL_TIME, NightSource.modeForAppTheme(5));
        assertEquals(NightSource.MODE_LIGHT_SENSOR, NightSource.modeForAppTheme(6));
        assertEquals(NightSource.MODE_SCREEN_BRIGHTNESS, NightSource.modeForAppTheme(7));
        assertEquals(NightSource.MODE_CAR_SIGNAL, NightSource.modeForAppTheme(8));
        assertEquals(NightSource.MODE_LOCATION, NightSource.modeForAppTheme(9));
        // 关键反例：AppTheme.DARK(2) 绝不能落到 NightMode.NIGHT(2)
        assertEquals(NightSource.APP_THEME_STATIC, NightSource.modeForAppTheme(2));
    }

    // ---- 常量必须与 Kotlin 枚举 / AOSP 常量对齐 ------------------------------

    @Test
    public void modeConstantsMatchSettingsNightModeEnum() {
        assertEquals(0, NightSource.MODE_AUTO);
        assertEquals(1, NightSource.MODE_DAY);
        assertEquals(2, NightSource.MODE_NIGHT);
        assertEquals(3, NightSource.MODE_MANUAL_TIME);
        assertEquals(4, NightSource.MODE_LIGHT_SENSOR);
        assertEquals(5, NightSource.MODE_SCREEN_BRIGHTNESS);
        assertEquals(6, NightSource.MODE_CAR_SIGNAL);
        assertEquals(7, NightSource.MODE_LOCATION);
        // 转发的纯策略直接引用本类的 MODE_*（不再重抄一份），这里只需确认它取到的名字一致，
        // 防止将来有人把其中一边改成自己的副本。
        assertEquals(NightSource.modeName(NightSource.MODE_CAR_SIGNAL),
                com.qplay.app.IccoaNightSourcePolicy.modeName(NightSource.MODE_CAR_SIGNAL));
        assertEquals(NightSource.modeName(NightSource.MODE_LOCATION),
                com.qplay.app.IccoaNightSourcePolicy.modeName(NightSource.MODE_LOCATION));
    }

    @Test
    public void everyModeIsLabelled() {
        for (int m = 0; m <= 7; m++) {
            String name = NightSource.modeName(m);
            assertTrue("模式 " + m + " 必须有可读名", name != null && !name.isEmpty());
            assertFalse(name.contains("未知"));
        }
        assertTrue(NightSource.modeName(99).contains("未知"));
    }

    @Test
    public void whyStringsSayWhatWasMissing() {
        // 这三行是上车判读的唯一依据：必须指出缺的是什么，而不是只说"不可用"
        assertTrue(NightSource.decide(NightSource.MODE_CAR_SIGNAL, raw()).why.contains("car_mode"));
        assertTrue(NightSource.decide(NightSource.MODE_LIGHT_SENSOR, raw()).why.contains("光照"));
        // 口径变迁：旧实现是「没有可用经纬度（既没开固定点，也没有实时定位）」；
        // 本次修复起坐标策略兜底到内置成都双流，正常路径不会再判 unknown，
        // 所以走到这里的只剩「策略层连兜底坐标都没给出」（取坐标抛异常）。
        String autoWhy = NightSource.decide(NightSource.MODE_AUTO, raw()).why;
        assertTrue(autoWhy, autoWhy.contains("坐标"));
        assertTrue("必须说清缺的是什么，否则上车只能猜", autoWhy.contains("未能给出任何坐标"));
    }
}
