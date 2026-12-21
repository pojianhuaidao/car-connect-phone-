package com.qplay.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.andrerinas.openheadunit.utils.NightSource;

import org.junit.Test;

/**
 * ICCOA 昼夜取源策略的回归门禁。
 *
 * <p>钉的是<b>在车上会安静给出错答案</b>的那几条路径 —— 它们都不会崩、不会报错，
 * 只会让投屏场景长期停在错误的主题上，而且比"什么都不发"更难查：
 * <ul>
 *   <li>AUTO 在没有可用定位时用的是写死的坐标，按绝对 UTC 比较，在中国整体偏几小时；</li>
 *   <li>LIGHT_SENSOR 在没有光照传感器的机器上会安静地报「白天」（车机实测：无传感器）；</li>
 *   <li>CAR_SIGNAL 在没有 {@code car_mode} 的机器上会「保留上一个值」，而第一个值恒为
 *       false（车机日志实证：{@code CAR_SIGNAL key 'car_mode' not present}）；</li>
 *   <li>三种情形都<b>回退深色</b>（0.1.9 起口径：车载数据源取不到值就默认深色）。
 *       不再退回框架昼夜位 —— 那个位只是系统设置的回声，拿它兜底会让设置项形同虚设。</li>
 * </ul>
 *
 * <p>判据已经统一成「这一次到底有没有算出值」（{@code NightSource.Result.known}）：
 * 旧版按模式白名单硬编码"哪些模式需要硬件"，漏掉了 CAR_SIGNAL / SCREEN_BRIGHTNESS ——
 * 两份能力表必然漏一处，这就是把它们合并的理由。
 *
 * <p>模式常量直接用 {@code NightSource.MODE_*}（不再在本类重抄一份），所以这里没有
 * 「两份常量必须相等」那种测试 —— 换成引用之后它们物理上就是同一个值。
 */
public class IccoaNightSourcePolicyTest {

    private static final int AUTO = NightSource.MODE_AUTO;
    private static final int LIGHT = NightSource.MODE_LIGHT_SENSOR;
    private static final int CAR = NightSource.MODE_CAR_SIGNAL;
    private static final int BRIGHT = NightSource.MODE_SCREEN_BRIGHTNESS;
    private static final int DAY = IccoaNightSourcePolicy.SEND_DAY;
    private static final int NIGHT = IccoaNightSourcePolicy.SEND_NIGHT;
    private static final int NONE = IccoaNightSourcePolicy.SEND_NONE;

    // ---- 优先级 1：算得出来，按用户选的那一路 --------------------------------

    @Test
    public void knownSourceWinsEvenAgainstTheSystemBit() {
        // 算得出来就用用户选的那一路，哪怕与系统夜间位相反（这正是"设置生效"的定义）
        assertEquals(DAY, IccoaNightSourcePolicy.decide(AUTO, true, false));
        assertEquals(NIGHT, IccoaNightSourcePolicy.decide(LIGHT, true, true));
        assertEquals(NIGHT, IccoaNightSourcePolicy.decide(CAR, true, true));
        assertEquals(DAY, IccoaNightSourcePolicy.decide(BRIGHT, true, false));
    }

    // ---- 优先级 2：算不出来，一律回退深色 ------------------------------------

    @Test
    public void unknownSourceFallsBackToDark() {
        // 无论哪一路、无论系统位是什么，取不到值就是深色（用户明令的回退规则）
        for (int mode : new int[]{AUTO, LIGHT, CAR, BRIGHT,
                NightSource.MODE_LOCATION, NightSource.MODE_MANUAL_TIME}) {
            assertEquals("模式 " + mode + " 取不到值必须回退深色",
                    NIGHT, IccoaNightSourcePolicy.decide(mode, false, false));
        }
        assertEquals(NIGHT, IccoaNightSourcePolicy.FALLBACK_SEND);
        assertTrue("回退值必须与 NightSource 的口径一致", NightSource.fallbackNight());
    }

    @Test
    public void fallbackNeverSendsNothing() {
        // 旧口径下"框架位未定义 → 不发"，会让手机停在上一次会话的主题上；
        // 新口径永远有一个确定值，不存在"不发"
        assertTrue(DayNightProbePolicy.isSendable(
                IccoaNightSourcePolicy.decide(AUTO, false, false)));
        assertTrue(DayNightProbePolicy.isSendable(
                IccoaNightSourcePolicy.decide(CAR, false, true)));
    }

    // ---- 与 SDK 取值必须一致 ------------------------------------------------

    @Test
    public void sdkValuesAreTheSameOnesTheProbeUses() {
        // 两处各抄一份就必须钉住相等，否则改一处漏一处，发出去的就是错值
        assertEquals(DayNightProbePolicy.SDK_DAY, DAY);
        assertEquals(DayNightProbePolicy.SDK_NIGHT, NIGHT);
        assertEquals(DayNightProbePolicy.SDK_UNKNOWN, NONE);
        assertFalse("NONE 绝不能被当成可发送值（SDK 对 UNKNOWN_MODE 直接 return false）",
                DayNightProbePolicy.isSendable(NONE));
    }

    // ---- "用了哪一路源"必须和"发了什么"一起判，否则日志会自相矛盾 ---------------

    @Test
    public void fallbackIsLabelledAsFallbackNotAsShared() {
        int send = IccoaNightSourcePolicy.decide(AUTO, false, false);
        int kind = IccoaNightSourcePolicy.sourceKind(false, send);
        assertEquals(IccoaNightSourcePolicy.KIND_FALLBACK, kind);
        String label = IccoaNightSourcePolicy.sourceLabel(AUTO, kind);
        assertTrue(label, label.contains("回退深色"));
        assertFalse("不能让日志读起来像「用户选的那一路生效了」", label.contains("共享设置项"));
        assertTrue(IccoaNightSourcePolicy.sendLine(send, label, true).contains("NIGHT_MODE(2)"));
    }

    @Test
    public void sharedSourceIsLabelledAsShared() {
        int send = IccoaNightSourcePolicy.decide(AUTO, true, true);
        assertEquals(IccoaNightSourcePolicy.KIND_SHARED, IccoaNightSourcePolicy.sourceKind(true, send));
        assertTrue(IccoaNightSourcePolicy.sourceLabel(AUTO, IccoaNightSourcePolicy.KIND_SHARED)
                .contains("日出/日落"));
    }

    @Test
    public void nothingSendableIsStillDistinguishableInTheLabel() {
        assertEquals(IccoaNightSourcePolicy.KIND_NONE,
                IccoaNightSourcePolicy.sourceKind(false, NONE));
        assertTrue(IccoaNightSourcePolicy.sourceLabel(AUTO, IccoaNightSourcePolicy.KIND_NONE)
                .contains("无可用源"));
    }

    // ---- 日志文案：上车只靠这几行判读 ----------------------------------------

    @Test
    public void everyOutcomeIsDistinguishableInLogs() {
        String sent = IccoaNightSourcePolicy.sendLine(NIGHT, "共享设置项[大灯 ILL+]", true);
        String rejected = IccoaNightSourcePolicy.sendLine(DAY, "回退深色（大灯 ILL+ 在本机算不出来）", false);
        String nothing = IccoaNightSourcePolicy.sendLine(NONE, "无可用源", false);
        assertTrue(sent.contains("NIGHT_MODE(2)"));
        assertTrue(sent.contains("已接受投递"));
        assertTrue(rejected.contains("DAY_MODE(1)"));
        assertTrue(rejected.contains("拒收"));
        assertTrue("不发的时候要说出为什么",
                nothing.contains("不发") && nothing.contains("宁可不发"));
        assertFalse(nothing, nothing.contains("已接受投递"));
    }

    @Test
    public void modeNamesAreHumanReadableForTheCarReport() {
        assertEquals("日出/日落", IccoaNightSourcePolicy.modeName(AUTO));
        assertTrue(IccoaNightSourcePolicy.modeName(LIGHT).contains("光照"));
        assertTrue(IccoaNightSourcePolicy.modeName(CAR).contains("大灯"));
        assertTrue(IccoaNightSourcePolicy.modeName(99).contains("未知"));
    }

    // ---- 与 NightSource 的口径必须一致（同一份设置，两条链不许算出不同的值）----

    @Test
    public void sameSourceVerdictDrivesTheSameSend() {
        // 车机实测组合：CAR_SIGNAL + 没有 car_mode → 算不出来 → 发 NIGHT（回退深色）
        NightSource.Raw raw = new NightSource.Raw();
        raw.carMode = -1;
        NightSource.Result src = NightSource.decide(CAR, raw);
        assertEquals(NIGHT, IccoaNightSourcePolicy.decide(CAR, src.known, src.isNight));

        // 同一组合下若本机真有 car_mode=0，就必须发 DAY（用户选的路径说了算）
        raw.carMode = 0;
        src = NightSource.decide(CAR, raw);
        assertEquals(DAY, IccoaNightSourcePolicy.decide(CAR, src.known, src.isNight));
    }
}
