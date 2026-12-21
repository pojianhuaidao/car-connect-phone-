package com.andrerinas.openheadunit.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 「日出/日落用哪个坐标」的回归门禁。
 *
 * <p>钉的是 0.1.9 上真实发生的那次故障：判据要求「10 分钟内的定位」，而 CarWith（ICCOA）
 * 侧根本没有定位来源（{@code GpsLocationService} 只由 AA 的连接回调启动），于是
 * 日出/日落被永久判成「算不出来」→ 回退深色 → 投屏主题一个值都不变。
 *
 * <p>同时也钉住反向的坑：{@code lastKnownLocation} 的默认值是内置成都坐标，
 * 未经写入就当有效坐标用，会让全国用户在错误的时刻切换（北京偏约 49 分钟）。
 */
public class SunriseLocationPolicyTest {

    private static final double FIXED_LAT = 30.5728;
    private static final double FIXED_LON = 103.9235;
    private static final double BJ_LAT = 39.9042;
    private static final double BJ_LON = 116.4074;
    /** 曾经被写入过的存储位置（刻意与固定点取不同值，免得断言分不清来源）。 */
    private static final double STORED_LAT = 22.5431;
    private static final double STORED_LON = 114.0579;

    // ---- 优先级：固定点 > 任意年龄定位 > 曾保存的位置 -------------------------

    @Test
    public void fixedPointWins() {
        SunriseLocationPolicy.Ref r = SunriseLocationPolicy.choose(
                FIXED_LAT, FIXED_LON, BJ_LAT, BJ_LON, true, 22.5, 114.0);
        assertNotNull(r);
        assertEquals(SunriseLocationPolicy.SOURCE_FIXED, r.source);
        assertEquals(FIXED_LAT, r.latitude, 1e-9);
    }

    @Test
    public void anyAgeFixIsAcceptedWithoutFreshnessRequirement() {
        // 车停着两小时不动，定位是旧的 —— 对日出日落依然有效（这正是旧实现的错）
        SunriseLocationPolicy.Ref r = SunriseLocationPolicy.choose(
                null, null, BJ_LAT, BJ_LON, false, null, null);
        assertNotNull("任意年龄的定位必须能用，否则车一停就判成没有坐标", r);
        assertEquals(SunriseLocationPolicy.SOURCE_ANY_AGE_FIX, r.source);
        assertEquals(BJ_LON, r.longitude, 1e-9);
    }

    @Test
    public void storedLocationCountsOnlyWhenItWasReallyWritten() {
        // 未写入过：内置默认值不冒充"用户所在位置"，掉到内置兜底档 —— 但不是把它当用户位置用
        SunriseLocationPolicy.Ref fallback = SunriseLocationPolicy.choose(
                null, null, null, null, false, STORED_LAT, STORED_LON);
        assertEquals(SunriseLocationPolicy.SOURCE_BUILT_IN_DEFAULT, fallback.source);
        // 写入过：它是用户/手机的真实位置，可以用
        SunriseLocationPolicy.Ref r = SunriseLocationPolicy.choose(
                null, null, null, null, true, BJ_LAT, BJ_LON);
        assertNotNull(r);
        assertEquals(SunriseLocationPolicy.SOURCE_STORED, r.source);
    }

    /**
     * 本次修复的口径变更：什么都没有时<b>不再返回 null</b>。
     *
     * <p>旧口径返回 null → {@code NightSource} 给 {@code known=false} → 回退深色。
     * 在 ICCOA 侧那几乎是常态（没有 AA 的定位喂数据），于是整场会话恒深色、再也回不到白天，
     * 而且回退日志被去重逻辑挡掉，现场完全静默。宁可时刻按成都偏几十分钟，也不要永远深色。
     */
    @Test
    public void nothingAvailableStillYieldsTheBuiltInPoint() {
        SunriseLocationPolicy.Ref r = SunriseLocationPolicy.choose(
                null, null, null, null, false, null, null);
        assertNotNull("必须永远有坐标，否则判定链会回退深色并卡死", r);
        assertEquals(SunriseLocationPolicy.SOURCE_BUILT_IN_DEFAULT, r.source);
        assertTrue(SunriseLocationPolicy.isBuiltInDefault(r));
        assertTrue(r.label().contains("成都双流"));
    }

    @Test
    public void builtInPointIsChengduShuangliu() {
        // 双流一带：北纬 30.4~30.7、东经 103.8~104.1；错到别的城市会让切换时刻偏几十分钟
        double lat = SunriseLocationPolicy.BUILT_IN_LATITUDE;
        double lon = SunriseLocationPolicy.BUILT_IN_LONGITUDE;
        assertTrue("兜底纬度必须在成都双流范围内: " + lat, lat > 30.4 && lat < 30.7);
        assertTrue("兜底经度必须在成都双流范围内: " + lon, lon > 103.8 && lon < 104.1);
        assertTrue("兜底坐标本身必须合法", SunriseLocationPolicy.isValid(lat, lon));
    }

    @Test
    public void invalidValuesStillFallBackInsteadOfReturningNull() {
        // 固定点/定位/存储位置全是垃圾值 → 仍要给出内置坐标，不能让链路断在 null 上
        assertNotNull(SunriseLocationPolicy.choose(0.0, 0.0, 91.0, 0.0, true, 999.0, 999.0));
    }

    // ---- 坐标合法性 ----------------------------------------------------------

    @Test
    public void invalidCoordinatesAreRejected() {
        assertFalse("(0,0) 是「没取到」的常见替身，不能拿去算日落",
                SunriseLocationPolicy.isValid(0.0, 0.0));
        assertFalse(SunriseLocationPolicy.isValid(91.0, 0.0));
        assertFalse(SunriseLocationPolicy.isValid(0.0, 181.0));
        assertFalse(SunriseLocationPolicy.isValid(Double.NaN, 1.0));
        assertTrue(SunriseLocationPolicy.isValid(-33.86, 151.21));
    }

    @Test
    public void invalidFixedPointFallsThroughToTheNextSource() {
        SunriseLocationPolicy.Ref r = SunriseLocationPolicy.choose(
                0.0, 0.0, BJ_LAT, BJ_LON, false, null, null);
        assertNotNull(r);
        assertEquals("固定点没填好时不该把整条链判死，应继续往下找",
                SunriseLocationPolicy.SOURCE_ANY_AGE_FIX, r.source);
    }

    @Test
    public void labelTellsWhereTheCoordinateCameFrom() {
        SunriseLocationPolicy.Ref fixed = new SunriseLocationPolicy.Ref(
                FIXED_LAT, FIXED_LON, SunriseLocationPolicy.SOURCE_FIXED);
        SunriseLocationPolicy.Ref fix = new SunriseLocationPolicy.Ref(
                BJ_LAT, BJ_LON, SunriseLocationPolicy.SOURCE_ANY_AGE_FIX);
        assertTrue(fixed.label().contains("固定位置"));
        assertTrue(fix.toString().contains("最近一次定位"));
    }
}
