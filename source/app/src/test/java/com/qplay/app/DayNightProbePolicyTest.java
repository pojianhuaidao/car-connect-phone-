package com.qplay.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.Test;

/**
 * 昼夜诊断策略的回归门禁。
 *
 * <p>钉的都是<b>在车上会静默失效或静默误判</b>的地方，而不是做形式覆盖：
 * <ul>
 *   <li>「关闭」绝不能被翻译成「发 UNKNOWN_MODE」—— SDK 对 {@code UNKNOWN_MODE} 是
 *       {@code return false}，一旦发出去，车上看是「发了但手机没反应」，
 *       这次上车要回答的问题（通道到底有没有效）就被永久污染；</li>
 *   <li>补发必须有上限，且只在被拒时补 —— 只试一次会把「控制通道还没就绪」误判成
 *       「手机不吃这条」；不设上限则会话被拆掉后还有一个定时器在跑；</li>
 *   <li>变化判定必须只认夜间位 —— 拿整个 {@code uiMode} 比较会把形态位的无关变化
 *       报成「昼夜变了」；</li>
 *   <li>uiMode 的翻译必须和 {@code android.content.res.Configuration} 的真实常量对齐，
 *       本类是重抄的整数，所以用仓库里<b>已有的真实日志读数</b>（{@code uiMode=17}）反向钉住。</li>
 * </ul>
 */
public class DayNightProbePolicyTest {

    private static final int UNKNOWN = DayNightProbePolicy.SDK_UNKNOWN;
    private static final int DAY = DayNightProbePolicy.SDK_DAY;
    private static final int NIGHT = DayNightProbePolicy.SDK_NIGHT;

    // ---- 强制值解析：错一个字节就会白跑一趟车 --------------------------------
    @Test
    public void onlyDayAndNightAreAcceptedAsForceValues() {
        assertEquals(DAY, DayNightProbePolicy.parseForceMode("1"));
        assertEquals(NIGHT, DayNightProbePolicy.parseForceMode("2"));
        // adb 传参常带空格/换行，不能因为一个空格就变成"没开"
        assertEquals(NIGHT, DayNightProbePolicy.parseForceMode(" 2 "));
        assertEquals(DAY, DayNightProbePolicy.parseForceMode("\t1\n"));
    }

    @Test
    public void unsetMeansSendNothing() {
        assertEquals("null（从未设置）→ 不发",
                DayNightProbePolicy.FORCE_NONE, DayNightProbePolicy.parseForceMode(null));
        assertEquals("空串 → 不发",
                DayNightProbePolicy.FORCE_NONE, DayNightProbePolicy.parseForceMode(""));
        assertEquals("显式 0 → 不发",
                DayNightProbePolicy.FORCE_NONE, DayNightProbePolicy.parseForceMode("0"));
        assertTrue("0 必须是「关」，不是「发 UNKNOWN_MODE」",
                DayNightProbePolicy.isOff(DayNightProbePolicy.parseForceMode("0")));
    }

    @Test
    public void garbageIsRejectedLoudlyNotSilently() {
        // 打错字若被当成"没设置"，人会一直以为开关已经打开了 —— 必须区别于 FORCE_NONE
        assertEquals(DayNightProbePolicy.FORCE_INVALID, DayNightProbePolicy.parseForceMode("abc"));
        assertEquals(DayNightProbePolicy.FORCE_INVALID, DayNightProbePolicy.parseForceMode("1.5"));
        assertEquals(DayNightProbePolicy.FORCE_INVALID, DayNightProbePolicy.parseForceMode("3"));
        assertEquals(DayNightProbePolicy.FORCE_INVALID, DayNightProbePolicy.parseForceMode("-1"));
        assertFalse("非法值绝对不许变成可发送",
                DayNightProbePolicy.isSendable(DayNightProbePolicy.parseForceMode("9")));
        assertTrue(DayNightProbePolicy.forceRejectLine("9").contains("9"));
    }

    @Test
    public void unknownModeIsNeverSendable() {
        assertFalse("SDK 对 UNKNOWN_MODE 直接 return false，永远不能发",
                DayNightProbePolicy.isSendable(UNKNOWN));
        assertFalse(DayNightProbePolicy.isSendable(DayNightProbePolicy.FORCE_NONE));
        assertFalse(DayNightProbePolicy.isSendable(DayNightProbePolicy.FORCE_INVALID));
        assertFalse(DayNightProbePolicy.isSendable(7));
        assertTrue(DayNightProbePolicy.isSendable(DAY));
        assertTrue(DayNightProbePolicy.isSendable(NIGHT));
    }

    // ---- 补发：既要能等到通道就绪，又必须有上限 -----------------------------
    @Test
    public void retryOnlyWhileFailingAndBounded() {
        assertFalse("成功就不再补", DayNightProbePolicy.shouldRetrySend(1, true));
        assertTrue(DayNightProbePolicy.shouldRetrySend(1, false));
        assertTrue("上限前一次都没成就继续补",
                DayNightProbePolicy.shouldRetrySend(
                        DayNightProbePolicy.FORCE_SEND_MAX_ATTEMPTS - 1, false));
        assertFalse("到上限必须停：会话可能被拆掉，不能留常驻定时器",
                DayNightProbePolicy.shouldRetrySend(
                        DayNightProbePolicy.FORCE_SEND_MAX_ATTEMPTS, false));
        assertFalse("上限之后更不许继续",
                DayNightProbePolicy.shouldRetrySend(
                        DayNightProbePolicy.FORCE_SEND_MAX_ATTEMPTS + 5, false));
    }

    // ---- 采样节律 ----------------------------------------------------------
    @Test
    public void samplingIsDueOnIntervalAndNeverFreezes() {
        assertFalse("未到周期不重采",
                DayNightProbePolicy.shouldSample(1000L, 0L, 5000L));
        assertTrue("到点即采",
                DayNightProbePolicy.shouldSample(5000L, 0L, 5000L));
        assertTrue("首次（哨兵）必须采",
                DayNightProbePolicy.shouldSample(1L, DayNightProbePolicy.NOT_READ, 5000L));
        assertTrue("时钟回拨宁可立刻重采，也不能因 now<last 永远不再采",
                DayNightProbePolicy.shouldSample(10L, 999_999L, 5000L));
    }

    @Test
    public void intervalConstantIsSaneForCarUse() {
        // 5 秒要能抓住进/出隧道（隧道昼夜切换是秒级事件），又不能长到错过它
        assertTrue(DayNightProbePolicy.SAMPLE_INTERVAL_MS >= 2_000L);
        assertTrue(DayNightProbePolicy.SAMPLE_INTERVAL_MS <= 10_000L);
    }

    @Test
    public void observerRescanIsThrottledTighterThanThePoll() {
        // 观察者限流（Settings 写入触发）必须比轮询重扫更密，否则设置改了要等半分钟才在报告里看到；
        // 但又必须真的存在下限：前装车机的车速/挡位等高频 key 也常驻 Settings.System，
        // 不限流就等于每次写入扫一遍全表。
        assertTrue(DayNightProbePolicy.MIN_RESCAN_MS > 0L);
        assertTrue(DayNightProbePolicy.MIN_RESCAN_MS < DayNightProbePolicy.RESCAN_INTERVAL_MS);
        assertFalse("2 秒内连续两次写入只许扫一次表",
                DayNightProbePolicy.shouldSample(1_000L, 0L, DayNightProbePolicy.MIN_RESCAN_MS));
        assertTrue(DayNightProbePolicy.shouldSample(2_000L, 0L, DayNightProbePolicy.MIN_RESCAN_MS));
    }

    @Test
    public void rescanIsSlowerThanSampling() {
        // 全表重扫与 5 秒采样解耦：转发只用 readRaw（读几个 key），三表遍历只在诊断时需要。
        // 若这里退化成跟采样同频，就等于在解码的同一台低端车机上每 5 秒再遍历两千行 Settings。
        assertTrue("重扫不许比采样更密",
                DayNightProbePolicy.RESCAN_INTERVAL_MS >= DayNightProbePolicy.SAMPLE_INTERVAL_MS);
        assertTrue("但也不能慢到看不出进隧道的切换",
                DayNightProbePolicy.RESCAN_INTERVAL_MS <= 60_000L);
    }

    // ---- 去重：一次切换在报告里只占一行 ------------------------------------
    @Test
    public void firstReadingIsAlwaysReportedAndRepeatsAreDropped() {
        assertTrue("哨兵 → 真实值必须算变化，否则基线之后第一路读数全丢",
                DayNightProbePolicy.changed(DayNightProbePolicy.NOT_READ, DAY));
        assertFalse(DayNightProbePolicy.changed(DAY, DAY));
        assertTrue(DayNightProbePolicy.changed(NIGHT, DAY));
        assertFalse("还没读到过就不许报",
                DayNightProbePolicy.changed(DAY, DayNightProbePolicy.NOT_READ));
    }

    @Test
    public void stringDiffMatchesIntDiffSemantics() {
        assertFalse(DayNightProbePolicy.changed("1", "1"));
        assertTrue(DayNightProbePolicy.changed("0", "1"));
        assertFalse(DayNightProbePolicy.changed("0", null));
    }

    @Test
    public void luxJitterBelowStepIsNotReported() {
        assertFalse(DayNightProbePolicy.luxChanged(120.0f, 120.4f));
        assertTrue(DayNightProbePolicy.luxChanged(120.0f, 125.0f));
        assertTrue("第一次读数必报", DayNightProbePolicy.luxChanged(-1f, 0.3f));
        assertFalse("无读数不报", DayNightProbePolicy.luxChanged(-1f, -1f));
    }

    // ---- uiMode 翻译：与仓库里已有的真实日志读数对齐 ------------------------
    @Test
    public void describesRealObservedUiModeValueCorrectly() {
        // uiMode=17 是本仓库日志里出现过的真实读数（初始快照提交 83fbb79 中的 release-run.log，
        // 以及工作区的 logcat-audio-verify.txt："UiModeManager: ... mNightMode=1; uiMode=17"），即 NORMAL + 白天。
        // 本类的常量是重抄的整数，所以用真值反向钉住，防止抄错位。
        String s = DayNightProbePolicy.describeUiMode(17);
        assertTrue(s, s.contains("NIGHT_NO"));
        assertTrue(s, s.contains("NORMAL"));
        assertFalse(DayNightProbePolicy.isNightByUiMode(17));
    }

    @Test
    public void describesCarNightCombination() {
        // UI_MODE_TYPE_CAR(0x02) | UI_MODE_NIGHT_YES(0x20) = 34
        int carNight = 0x02 | 0x20;
        assertTrue(DayNightProbePolicy.isNightByUiMode(carNight));
        String s = DayNightProbePolicy.describeUiMode(carNight);
        assertTrue(s, s.contains("NIGHT_YES"));
        assertTrue(s, s.contains("CAR"));
    }

    @Test
    public void undefinedNightBitIsNotGuessedAsNight() {
        assertFalse("夜间位未定义时不得谎报成夜间",
                DayNightProbePolicy.isNightByUiMode(0x01));
        assertTrue(DayNightProbePolicy.nightName(0x01).contains("UNDEFINED"));
    }

    @Test
    public void nightBitOnlyComparisonDrivesTheChangeLine() {
        // 变化判定用「夜间位」而不是整个 uiMode：形态位从 NORMAL(1) 变 CAR(2) 而昼夜没变时，
        // 拿整值比较会误报成"昼夜变了"。这里把两种口径的区别钉死。
        int dayNormal = 0x01 | 0x10;        // NORMAL + 白天
        int dayCar = 0x02 | 0x10;           // CAR + 白天（昼夜没变，只有形态位变了）
        int nightCar = 0x02 | 0x20;         // CAR + 夜间
        assertFalse("同昼夜、仅形态位变化 → 不许报",
                DayNightProbePolicy.changed(dayNormal & 0x30, dayCar & 0x30));
        assertTrue("真入夜 → 必须报",
                DayNightProbePolicy.changed(dayNormal & 0x30, nightCar & 0x30));
        assertTrue(DayNightProbePolicy.uiModeChangedLine(0x02 | 0x20).contains("现在是夜间"));
        assertTrue(DayNightProbePolicy.uiModeChangedLine(0x01 | 0x10).contains("现在是白天"));
    }

    // 夜间位 → SDK 值的判定与转发日志文案已迁到 IccoaNightSourcePolicy，
    // 对应断言在 IccoaNightSourcePolicyTest。这里刻意不留第二份。

    @Test
    public void forwardingIsOnByDefaultAndOnlyExplicitlyOffTurnsItOff() {
        // 默认开：Settings.Global 按设备存，车机上忘拨开关就会把"没开"看成"不生效"
        assertTrue("从未设置 = 开", DayNightProbePolicy.isForwardEnabled(null));
        assertTrue("空串 = 开", DayNightProbePolicy.isForwardEnabled(""));
        assertTrue("1 = 开", DayNightProbePolicy.isForwardEnabled("1"));
        assertTrue("任意其它值 = 开（宁可照默认走，也不要静默不发）",
                DayNightProbePolicy.isForwardEnabled("on"));
        // 显式关闭接受一整个"关词族"：只认 0 的话，写 false 的人会得到相反的行为
        assertFalse(DayNightProbePolicy.isForwardEnabled("0"));
        assertFalse(DayNightProbePolicy.isForwardEnabled(" 0 "));
        assertFalse(DayNightProbePolicy.isForwardEnabled("false"));
        assertFalse(DayNightProbePolicy.isForwardEnabled("OFF"));
        assertFalse(DayNightProbePolicy.isForwardEnabled("No"));
    }

    @Test
    public void standaloneSamplingStillRequiresExplicitOne() {
        // 与转发刻意相反：台架自跑会在"没有会话"时常驻 5 秒轮询，默认开等于给每台设备加负载
        assertFalse(DayNightProbePolicy.isSwitchOn(null));
        assertFalse(DayNightProbePolicy.isSwitchOn(""));
        assertTrue(DayNightProbePolicy.isSwitchOn("1"));
    }

    @Test
    public void startupLineMatchesTheActualSendGate() {
        // 这段文案是上车唯一的判读依据：与门禁不一致会把人直接误导一整个来回。
        // 注意第一个参数是"强制值"本身，所以没强制时必须传 FORCE_NONE —— 传 1/2 就是强制态了。
        final int none = DayNightProbePolicy.FORCE_NONE;
        assertTrue(DayNightProbePolicy.sendStateLine(DAY, false).contains("强制值"));

        String on = DayNightProbePolicy.sendStateLine(none, true);
        assertTrue(on, on.contains("转发默认开"));
        assertTrue(on, on.contains(DayNightProbePolicy.SETTING_FORWARD));

        String off = DayNightProbePolicy.sendStateLine(none, false);
        assertTrue(off, off.contains("关掉"));
        assertFalse(off, off.contains("会发给手机"));

        // 强制值优先：此时不提"默认开"，否则会被读成两件事都在动
        String forced = DayNightProbePolicy.sendStateLine(DAY, true);
        assertFalse(forced, forced.contains("转发默认开"));
    }

    @Test
    public void settingNamesAreStableStrings() {
        // 这三个字符串是交付文档里给用户的 adb 命令，改名等于让文档失效
        assertEquals("miauto_force_daynight", DayNightProbePolicy.SETTING_FORCE);
        assertEquals("miauto_daynight_probe", DayNightProbePolicy.SETTING_PROBE_STANDALONE);
        assertEquals("miauto_daynight_forward", DayNightProbePolicy.SETTING_FORWARD);
    }

    // ---- 候选 key 与全表过滤 ----------------------------------------------
    @Test
    public void candidateListStillContainsTheKeyTheReportAssumed() {
        // car_mode 必须被点名试读 —— 这是报告唯一提到的信号，车上要能直接看到它在不在
        assertTrue(Arrays.asList(DayNightProbePolicy.namedCandidates()).contains("car_mode"));
        // 平板实测证明 MIUI/AOSP 那两路更可能在，也必须点名
        assertTrue(Arrays.asList(DayNightProbePolicy.namedCandidates()).contains("dark_mode_enable"));
        assertTrue(Arrays.asList(DayNightProbePolicy.namedCandidates()).contains("ui_night_mode"));
    }

    @Test
    public void allThreeSettingsTablesAreScanned() {
        // 只扫 System 会漏：AOSP 框架昼夜值历来在 Secure，MIUI 私有开关在 System，
        // 少数 ROM 放 Global。三张表都扫 + 读不到的如实报，才是"应用侧到底能看到什么"的答案。
        assertArrayEquals(new String[] { "system", "secure", "global" },
                DayNightProbePolicy.SETTINGS_TABLES);
    }

    @Test
    public void probeSwitchIsStrictlyOne() {
        // 台架开关只认恰好 "1"："true"/"2"/空串都不该让一个常驻轮询悄悄跑起来
        assertTrue(DayNightProbePolicy.isSwitchOn("1"));
        assertTrue(DayNightProbePolicy.isSwitchOn(" 1 "));
        assertFalse(DayNightProbePolicy.isSwitchOn(null));
        assertFalse(DayNightProbePolicy.isSwitchOn(""));
        assertFalse(DayNightProbePolicy.isSwitchOn("0"));
        assertFalse(DayNightProbePolicy.isSwitchOn("true"));
    }

    @Test
    public void standaloneModeAlwaysEndsByItself() {
        // 台架模式没有会话收尾点，必须有自动停：忘了关的开关不该变成常驻 5 秒轮询
        assertTrue(DayNightProbePolicy.STANDALONE_MAX_MS > 0L);
        assertTrue("至少要够读一次深色切换", DayNightProbePolicy.STANDALONE_MAX_MS >= 60_000L);
        assertTrue("但不能长到变成一个忘掉的后台任务",
                DayNightProbePolicy.STANDALONE_MAX_MS <= 30 * 60_000L);
    }

    @Test
    public void interestingNameMatchesDayNightWordRoots() {
        assertTrue(DayNightProbePolicy.isInterestingName("car_mode"));
        assertTrue(DayNightProbePolicy.isInterestingName("ui_night_mode"));
        assertTrue(DayNightProbePolicy.isInterestingName("DAY_NIGHT"));
        assertTrue(DayNightProbePolicy.isInterestingName("illum_level"));
        assertTrue(DayNightProbePolicy.isInterestingName("theme_mode"));
        assertTrue("大小写混写的 ROM 也要命中", DayNightProbePolicy.isInterestingName("AutoNight"));
        // 下面三条是平板台架实测补进来的词根：只有 night|day|light|... 时，
        // MIUI 真正的深色开关一条都命中不到 —— 探针跑了但结论里没有真信号，最浪费的一种失败。
        assertTrue(DayNightProbePolicy.isInterestingName("dark_mode_enable"));
        assertTrue(DayNightProbePolicy.isInterestingName("dark_mode_sunrise_time"));
        assertTrue(DayNightProbePolicy.isInterestingName("dark_mode_sunset_time"));
    }

    @Test
    public void interestingNameRejectsUnrelatedKeys() {
        assertFalse(DayNightProbePolicy.isInterestingName("bluetooth_name"));
        assertFalse(DayNightProbePolicy.isInterestingName("wifi_on"));
        assertFalse(DayNightProbePolicy.isInterestingName("volume_music"));
        // screen_brightness 刻意不列入：自动亮度下它会持续抖动，把真正的昼夜差异淹掉；
        // 若那台车真是用亮度代表昼夜，全表差异日志仍会把它显出来（name 命中不了但值变了也不报），
        // 所以这是一个"宁缺勿滥"的取舍，不是漏写。
        assertFalse(DayNightProbePolicy.isInterestingName("screen_brightness"));
        assertFalse(DayNightProbePolicy.isInterestingName(null));
        assertFalse(DayNightProbePolicy.isInterestingName(""));
    }

    @Test
    public void acceptedFalsePositivesAreDeliberate() {
        // light 词根会误伤 highlight_*；宁可多打几行（有上限），也不能漏掉真信号
        assertTrue(DayNightProbePolicy.isInterestingName("highlight_color"));
    }

    @Test
    public void nullAndMultilineValuesAreCollapsedToOneReportableToken() {
        // 值归一化不是格式洁癖：NULL 列若不归一，差异判定每轮都把空值 key 当成"没见过"，
        // 无限重报「新出现」；值里带换行则会撕断按行收集的 DiAuto 报告。
        assertEquals("(空)", DayNightProbePolicy.safeValue(null));
        assertEquals("(空)", DayNightProbePolicy.safeValue(""));
        assertEquals("(空)", DayNightProbePolicy.safeValue("   \n "));
        assertEquals("a b", DayNightProbePolicy.safeValue("a\nb"));
        assertEquals("a b", DayNightProbePolicy.safeValue("a\r\n\tb"));
        // 平板实测到的真实形态：global:audio_switch_day_hour_time 的值就带换行
        assertFalse(DayNightProbePolicy.safeValue("2026-10-22\n11,12").contains("\n"));
    }

    @Test
    public void longValuesAreTruncatedAndTruncationIsIdempotent() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 400; i++) sb.append('x');     // ROM 里有几百字的 JSON 值
        String once = DayNightProbePolicy.safeValue(sb.toString());
        assertTrue(once.length() <= DayNightProbePolicy.MAX_VALUE_LEN + 1);
        assertTrue(once.endsWith("…"));
        // 幂等：差异比对时值会被读两次再比较，若不幂等就会每轮都"变了"
        assertEquals(once, DayNightProbePolicy.safeValue(once));
    }

    @Test
    public void diffIsRestrictedToWordRootMatches() {
        // 整表比对在真机上会因行序不稳定+截断上限产生上百条假「新出现」（平板第一版就是这么翻车的）
        assertTrue(DayNightProbePolicy.isDiffableName("system:dark_mode_enable"));
        assertTrue(DayNightProbePolicy.isDiffableName("secure:ui_night_mode"));
        assertTrue("car_mode 没有昼夜词根，靠点名保留",
                DayNightProbePolicy.isDiffableName("system:car_mode"));
        assertTrue("无冒号前缀也要能判", DayNightProbePolicy.isDiffableName("night_mode"));
        assertFalse(DayNightProbePolicy.isDiffableName("global:airplane_mode_on"));
        assertFalse(DayNightProbePolicy.isDiffableName("system:screen_off_timeout"));
        assertFalse(DayNightProbePolicy.isDiffableName(null));
        // 表名不参与判定：否则 "system:" 里的某些词根会误放行整张表
        assertFalse(DayNightProbePolicy.isDiffableName("system:airplane_mode_on"));
    }

    @Test
    public void keepInterestingFiltersAndCaps() {
        Set<String> in = new LinkedHashSet<>(Arrays.asList(
                "bluetooth_name", "car_mode", "ui_night_mode", "wifi_on", "theme_mode"));
        assertArrayEquals("保持顺序，只留命中的",
                new String[] { "car_mode", "ui_night_mode", "theme_mode" },
                DayNightProbePolicy.keepInteresting(in, 10));
        assertEquals("截断到上限",
                2, DayNightProbePolicy.keepInteresting(in, 2).length);
        assertEquals(0, DayNightProbePolicy.keepInteresting(null, 5).length);
        assertEquals(0, DayNightProbePolicy.keepInteresting(in, 0).length);
    }

    // ---- 日志文案：上车只能靠这几行读结论 ---------------------------------
    @Test
    public void sendLineStatesBothOutcomesDistinctly() {
        String ok = DayNightProbePolicy.sendLine(NIGHT, 1, true);
        String bad = DayNightProbePolicy.sendLine(DAY, 2, false);
        assertTrue(ok.contains("NIGHT_MODE(2)"));
        assertTrue(bad.contains("DAY_MODE(1)"));
        assertTrue("被拒时必须提示「通道未就绪」，否则会误判成手机不吃这条",
                bad.contains("未就绪"));
        assertTrue(ok.contains("第 1 次"));
        assertTrue(bad.contains("第 2 次"));
        assertFalse("日志是给 Logcat 看的，不许带 HTML", ok.contains("<"));
    }

    @Test
    public void settingsDiffLineShowsNameAndValues() {
        String l = DayNightProbePolicy.settingsChangedLine("car_mode", "0", "1");
        assertTrue(l.contains("car_mode"));
        assertTrue(l.contains("0 → 1"));
        assertTrue("新出现的 key 也要能认出",
                DayNightProbePolicy.settingsChangedLine("ui_night_mode", null, "1")
                        .contains("新出现"));
    }

    // ---- 初值等首帧光照读数 ----------------------------------------------
    // 踩过的坑：SensorManager 没有同步读接口，begin() 里的初值判定拿到 lastLux=-1，
    // 「光照传感器」这条路径就先退回框架位；框架位与光照判定相反时手机端会闪一次错主题。

    @Test
    public void waitsForFirstLuxOnlyOnLightSensorPath() {
        assertTrue("光照路径还没有读数 → 必须等，否则初值会先退框架位发一条错的",
                DayNightProbePolicy.waitForFirstLux(
                        com.andrerinas.openheadunit.utils.NightSource.MODE_LIGHT_SENSOR,
                        -1f, 1));
        assertFalse("读数到手就不必再等",
                DayNightProbePolicy.waitForFirstLux(
                        com.andrerinas.openheadunit.utils.NightSource.MODE_LIGHT_SENSOR,
                        37.5f, 1));
        assertFalse("别的路径现读现得，等它没有意义",
                DayNightProbePolicy.waitForFirstLux(
                        com.andrerinas.openheadunit.utils.NightSource.MODE_CAR_SIGNAL,
                        -1f, 1));
    }

    @Test
    public void stopsWaitingAfterCapSoInitialIsNeverDropped() {
        int max = DayNightProbePolicy.INITIAL_LUX_WAIT_ATTEMPTS;
        assertTrue(DayNightProbePolicy.waitForFirstLux(
                com.andrerinas.openheadunit.utils.NightSource.MODE_LIGHT_SENSOR,
                -1f, max - 1));
        assertFalse("等满必须照发：车机实测「光照传感器 无」，无限等等于初值永不发送",
                DayNightProbePolicy.waitForFirstLux(
                        com.andrerinas.openheadunit.utils.NightSource.MODE_LIGHT_SENSOR,
                        -1f, max));
        assertTrue("上限必须是有限的正数",
                max > 0 && max <= 20 && DayNightProbePolicy.INITIAL_LUX_WAIT_MS > 0);
    }

    // ---- 回退提示的节流 ----------------------------------------------------
    // 通道未就绪时发送失败会清 lastSent，于是每 5 秒都走到「按规则回退深色」那条提示。
    // 不节流的话一台没有传感器的机器上每分钟 12 条，DiAuto 报告会被刷满。

    @Test
    public void fallbackHintIsThrottledButNeverSilent() {
        assertTrue("首条必打", DayNightProbePolicy.shouldLogFallback(1000L, 0L, false));
        assertTrue("强制（初值/用户改设置）必打",
                DayNightProbePolicy.shouldLogFallback(2000L, 1000L, true));
        assertFalse("5 秒后的重复不要打",
                DayNightProbePolicy.shouldLogFallback(6000L, 1000L, false));
        assertTrue("超过间隔要能再打一条，否则无法判断它还在回退",
                DayNightProbePolicy.shouldLogFallback(
                        1000L + DayNightProbePolicy.FALLBACK_LOG_INTERVAL_MS, 1000L, false));
    }

    // ---- 台架时长可配 ------------------------------------------------------
    // 默认 10 分钟只够"读一次即时信号"；验证日出日落要跨越切换时刻，至少半小时。

    @Test
    public void standaloneMinutesAreConfigurableAndBounded() {
        assertEquals(DayNightProbePolicy.STANDALONE_MAX_MS,
                DayNightProbePolicy.parseStandaloneMaxMs(null));
        assertEquals(60 * 60_000L, DayNightProbePolicy.parseStandaloneMaxMs("60"));
        assertEquals("非法值回默认，绝不留下永不停止的定时器",
                DayNightProbePolicy.STANDALONE_MAX_MS,
                DayNightProbePolicy.parseStandaloneMaxMs("abc"));
        assertEquals(DayNightProbePolicy.STANDALONE_MAX_MS,
                DayNightProbePolicy.parseStandaloneMaxMs("0"));
        assertEquals(DayNightProbePolicy.STANDALONE_MAX_MS,
                DayNightProbePolicy.parseStandaloneMaxMs("-5"));
        assertEquals(DayNightProbePolicy.STANDALONE_MAX_MS,
                DayNightProbePolicy.parseStandaloneMaxMs(
                        String.valueOf(DayNightProbePolicy.STANDALONE_MINUTES_MAX + 1)));
    }
}
