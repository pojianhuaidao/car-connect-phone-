package com.qplay.app;

import static com.qplay.app.NonMusicBufferingPolicy.bufferingMsFor;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.Test;

/**
 * 导航/通知音杂音修复的回归门禁。
 *
 * <p>钉四件事，每件都对应一个会静默失效的失败模式：
 * <ul>
 *   <li>值必须落在 SDK 真正接受的区间内 —— {@code updateAudioPlayParams} 对越界值是<b>直接丢弃、
 *       不打日志、不报错</b>的，写错就会"改了但水位还是 100ms"，在车上根本看不出来；</li>
 *   <li>音乐绝不参与（它由手机按 600ms 档远端调节，是今天唯一被验证过不卡的流）；</li>
 *   <li>通话不参与（牵扯 {@code isVoiceCommunication()} 的通话态）；</li>
 *   <li>会话建立时预推的音源集合必须与判定表完全一致，否则改一处漏一处。</li>
 * </ul>
 */
public class NonMusicBufferingPolicyTest {

    private static final int MUSIC = 16;
    private static final int NOTIFICATION = 5;
    private static final int TTS = 6;
    private static final int RING = 4;
    private static final int SYSTEM = 7;
    private static final int AI_ASSISTANT = 3;
    private static final int IP_CALL = 1;
    private static final int MODEM_CALL = 2;
    private static final int UNDEFINED = 0;

    // ---- 值必须真的能生效 ------------------------------------------------------

    @Test
    public void targetValueIsInsideTheWindowTheSdkActuallyAccepts() {
        // 越界=静默丢弃，所以这条不是形式主义：它一旦失败，整个修复等于没做。
        assertTrue("目标水位必须 ≥ SDK 下限，否则被丢弃",
                NonMusicBufferingPolicy.TARGET_BUFFERING_MS >= NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS);
        assertTrue("目标水位必须 ≤ 非音乐流上限 300ms，否则被丢弃",
                NonMusicBufferingPolicy.TARGET_BUFFERING_MS <= NonMusicBufferingPolicy.SDK_NON_MUSIC_MAX_BUFFERING_MS);
        assertTrue("上限本身不许越过 SDK 给非音乐流的天花板",
                NonMusicBufferingPolicy.SDK_NON_MUSIC_MAX_BUFFERING_MS
                        <= NonMusicBufferingPolicy.SDK_MUSIC_MAX_BUFFERING_MS);
    }

    @Test
    public void outOfRangeValuesGetClampedIntoTheAcceptedWindow() {
        assertEquals(NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS, NonMusicBufferingPolicy.clampForNonMusic(50));
        assertEquals(NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS, NonMusicBufferingPolicy.clampForNonMusic(0));
        assertEquals(NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS, NonMusicBufferingPolicy.clampForNonMusic(-500));
        assertEquals(NonMusicBufferingPolicy.SDK_NON_MUSIC_MAX_BUFFERING_MS, NonMusicBufferingPolicy.clampForNonMusic(9999));
        assertEquals(250, NonMusicBufferingPolicy.clampForNonMusic(250));
    }

    @Test
    public void whatWeHandTheSdkIsAlwaysInRange() {
        for (int type : new int[]{MUSIC, NOTIFICATION, TTS, RING, SYSTEM, AI_ASSISTANT, IP_CALL, MODEM_CALL, UNDEFINED}) {
            int ms = bufferingMsFor(type);
            assertTrue("音源 " + type + " 的值必须为 0 或落在可接受区间",
                    ms == 0 || (ms >= NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS
                            && ms <= NonMusicBufferingPolicy.SDK_NON_MUSIC_MAX_BUFFERING_MS));
        }
    }

    // ---- 谁被抬、谁绝不被动 --------------------------------------------------

    @Test
    public void navigationAndNotificationGetRaised() {
        assertEquals(250, bufferingMsFor(TTS));
        assertEquals(250, bufferingMsFor(NOTIFICATION));
    }

    @Test
    public void musicIsNeverTouched() {
        // 音乐由手机远端调到 600ms 档、实测队列从不回填；我们一插进去就成了第二个变量。
        assertEquals(0, bufferingMsFor(MUSIC));
    }

    @Test
    public void callAndUnknownTypesAreLeftAlone() {
        // 通话牵扯 isVoiceCommunication()/MediaSession；未识别取值不替 SDK 做主。
        assertEquals(0, bufferingMsFor(IP_CALL));
        assertEquals(0, bufferingMsFor(MODEM_CALL));
        assertEquals(0, bufferingMsFor(UNDEFINED));
        assertEquals(0, bufferingMsFor(12345));
    }

    @Test
    public void theStillFlooredTypesAreExplicitlyKnown() {
        // 铃声/系统音/语音助手走同一条"非音乐=100ms 起步"的路，理论上同样会碎。
        // 本次没有它们的实车样本，所以刻意不一起改 —— 这条断言的作用是：哪天要扩，必须是有意识地
        // 改这里，而不是被人顺手"补全"掉。
        assertEquals(0, bufferingMsFor(RING));
        assertEquals(0, bufferingMsFor(SYSTEM));
        assertEquals(0, bufferingMsFor(AI_ASSISTANT));
    }

    // ---- 两处表必须一致，且只调水位不调语速 ----------------------------------

    @Test
    public void theConnectTimePrimingSetMatchesTheDecisionTableExactly() {
        Set<Integer> primed = new LinkedHashSet<>();
        for (int t : NonMusicBufferingPolicy.typesToPrime()) primed.add(t);
        Set<Integer> wanted = new LinkedHashSet<>();
        for (int t : new int[]{MUSIC, NOTIFICATION, TTS, RING, SYSTEM, AI_ASSISTANT, IP_CALL, MODEM_CALL}) {
            if (bufferingMsFor(t) > 0) wanted.add(t);
        }
        assertEquals("预推集合与判定表漂移了：某音源会被漏推或错推", wanted, primed);
        assertArrayEquals(new int[]{NOTIFICATION, TTS}, NonMusicBufferingPolicy.typesToPrime());
        assertTrue(primed.contains(TTS));
        assertTrue(!primed.contains(MUSIC));
    }

    @Test
    public void speedAdjustStepStaysAtTheSdkDefault() {
        // 本次治的是"回填等待"。改步进会同时动语速，是另一个变量，不顺手带。
        assertEquals(10, NonMusicBufferingPolicy.speedAdjustStepMs());
        assertTrue(NonMusicBufferingPolicy.speedAdjustStepMs()
                >= NonMusicBufferingPolicy.SDK_MIN_ADJUST_STEP_MS);
    }

    // ---- 水位日志必须按音源各一条 --------------------------------------------

    @Test
    public void eachRaisedSourceGetsItsOwnLogLine() {
        // 这是真实踩过的坑：第一版用一个大 boolean 当"报过了"，第一个命中的音源（通知）把日志吃光，
        // 导航明明也被抬了却在报告里查不到，在车上就会被读成"导航没生效"。
        int[] none = new int[0];
        assertTrue(NonMusicBufferingPolicy.shouldAnnounce(none, TTS));
        assertTrue(NonMusicBufferingPolicy.shouldAnnounce(none, NOTIFICATION));

        int[] afterNotification = NonMusicBufferingPolicy.noteAnnounced(none, NOTIFICATION);
        assertTrue("报过通知不能再顺手把导航也吞掉",
                NonMusicBufferingPolicy.shouldAnnounce(afterNotification, TTS));
    }

    @Test
    public void aSourceOnlyGetsAnnouncedOnce() {
        int[] once = NonMusicBufferingPolicy.noteAnnounced(new int[0], TTS);
        assertTrue(!NonMusicBufferingPolicy.shouldAnnounce(once, TTS));
        // 记账是幂等的：同一音源重复记不会把台账撑大（每句播报都会走一次这个分支）
        assertEquals(1, NonMusicBufferingPolicy.noteAnnounced(once, TTS).length);
    }

    @Test
    public void sourcesWeDoNotTouchNeverAnnounce() {
        int[] none = new int[0];
        assertTrue(!NonMusicBufferingPolicy.shouldAnnounce(none, MUSIC));
        assertTrue(!NonMusicBufferingPolicy.shouldAnnounce(none, IP_CALL));
        assertTrue(!NonMusicBufferingPolicy.shouldAnnounce(none, RING));
        assertTrue(!NonMusicBufferingPolicy.isBufferingTarget(MUSIC));
    }

    @Test
    public void everyTargetedSourceCanRenderItsOwnLine() {
        for (int t : NonMusicBufferingPolicy.typesToPrime()) {
            String line = NonMusicBufferingPolicy.announceLine(t, "STREAM_X");
            assertTrue("日志必须带上实际请求值，否则与越界被丢弃的情形在报告里长得一样",
                    line.contains(bufferingMsFor(t) + "ms"));
            assertTrue("日志必须带上下限，越界是静默丢弃的",
                    line.contains(NonMusicBufferingPolicy.SDK_MIN_BUFFERING_MS + "~"
                            + NonMusicBufferingPolicy.SDK_NON_MUSIC_MAX_BUFFERING_MS));
        }
    }

}
