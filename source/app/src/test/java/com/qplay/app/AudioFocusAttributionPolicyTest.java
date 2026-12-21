package com.qplay.app;

import static com.qplay.app.AudioFocusAttributionPolicy.specFor;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

/**
 * 断音根因修复的回归门禁。
 *
 * <p>这里每一条都对应一个<b>已经踩过的坑</b>，不是为覆盖率而写：
 * <ul>
 *   <li>音乐与通知共享同一焦点键 ⇒ 通知放完把音乐的状态一起 abandon（本次要修的洞）；</li>
 *   <li>非音乐音源配 {@code focusGain=1} ⇒ 音乐收到永久 LOSS 并被代发 MEDIA_PAUSE
 *       （v0.1.8.2 就是这么把事情办得更糟的，见 IccoaManager 里的注释）；</li>
 *   <li>顺手改播放属性 ⇒ 提示音落进车机通知音量带，音量 0 的车型直接听不见。</li>
 * </ul>
 */
public class AudioFocusAttributionPolicyTest {

    private static final int MUSIC = 16;
    private static final int NOTIFICATION = 5;
    private static final int RING = 4;
    private static final int SYSTEM = 7;
    private static final int TTS = 6;
    private static final int AI_ASSISTANT = 3;
    private static final int IP_CALL = 1;
    private static final int MODEM_CALL = 2;
    private static final int UNDEFINED = 0;

    private static final int GAIN = 1;

    /** 本类会给出身份的音源（Java 8：测试也在 source/target 1.8 下编译，不能用 List.of）。 */
    private static final int[] SPLIT_TYPES = {MUSIC, NOTIFICATION, RING, SYSTEM, TTS, AI_ASSISTANT};

    // ---- 本次修复的正身：音乐和通知不能再共享焦点状态 ----------------------------

    @Test
    public void musicAndNotificationNoLongerShareAFocusState() {
        assertNotEquals(
                "音乐与通知撞键 = 共用同一份 AudioFocusState，通知 abandon 会把音乐一起带走",
                AudioFocusAttributionPolicy.focusKey(specFor(MUSIC)),
                AudioFocusAttributionPolicy.focusKey(specFor(NOTIFICATION)));
    }

    @Test
    public void everySplitSourceGetsItsOwnFocusState() {
        Map<String, Integer> keys = new LinkedHashMap<>();
        for (int type : SPLIT_TYPES) {
            String key = AudioFocusAttributionPolicy.focusKey(specFor(type));
            assertNull("焦点键撞车：" + type + " 与 " + keys.get(key) + " 共用 " + key, keys.get(key));
            keys.put(key, type);
        }
        assertEquals(SPLIT_TYPES.length, keys.size());
    }

    /**
     * 六把焦点键的完整快照。
     *
     * <p>本类为了让单测能跑在 JVM 上，framework 的 usage/contentType 是手抄的字面量 —— 抄错不会编译
     * 失败，只会让某个音源悄悄以别的身份去申请焦点（实测差点把 USAGE_NOTIFICATION 写成 11，那其实是
     * USAGE_NOTIFICATION_COMMUNICATION_DELAYED）。这张表就是把「抄对的结果」钉死：改任何字面量都会
     * 在这里失败，逼着改的人回去核对 {@code javap -constants android.media.AudioAttributes}。
     */
    @Test
    public void focusKeysAreExactlyTheTranscribedIdentities() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("1_1_2",   "music          = GAIN(1)      / USAGE_MEDIA(1)          / CONTENT_TYPE_MUSIC(2)");
        expected.put("3_5_4",   "notification   = DUCK(3)      / USAGE_NOTIFICATION(5)   / SONIFICATION(4)");
        expected.put("3_6_4",   "ring           = DUCK(3)      / USAGE_NOTIF_RINGTONE(6) / SONIFICATION(4)");
        expected.put("3_13_4",  "system         = DUCK(3)      / USAGE_ASSIST_SONIF(13)  / SONIFICATION(4)");
        expected.put("3_12_1",  "tts            = DUCK(3)      / USAGE_NAV_GUIDANCE(12)  / SPEECH(1)");
        expected.put("3_16_1",  "aiAssistant    = DUCK(3)      / USAGE_ASSISTANT(16)     / SPEECH(1)");

        Map<String, String> actual = new LinkedHashMap<>();
        for (int type : SPLIT_TYPES) {
            actual.put(AudioFocusAttributionPolicy.focusKey(specFor(type)), Integer.toString(type));
        }
        assertEquals("焦点键表被改动（先回 IccoaManager 注释核对 framework 常量取值）",
                expected.keySet(), actual.keySet());
    }

    // ---- 音乐那一行必须与今天逐字节相同（零回归） --------------------------------

    @Test
    public void musicKeepsTheSdkDefaultIdentityExactly() {
        assertEquals("音乐一旦改了身份，就等于改动了今天唯一被验证过能出声的那条路",
                AudioFocusAttributionPolicy.sdkDefaultFocusKey(),
                AudioFocusAttributionPolicy.focusKey(specFor(MUSIC)));

        AudioFocusAttributionPolicy.Spec music = specFor(MUSIC);
        assertEquals(GAIN, music.focusGain);
    }

    // ---- v0.1.8.2 的翻车点：非音乐音源绝不能申请成 GAIN --------------------------

    @Test
    public void noNonMusicSourceMayRequestPermanentGain() {
        for (int type : SPLIT_TYPES) {
            if (type == MUSIC) continue;
            assertNotEquals(
                    "focusGain=1 会被直接当 AUDIOFOCUS_GAIN 用，音乐收到永久 LOSS、还会被代发 MEDIA_PAUSE",
                    GAIN, specFor(type).focusGain);
        }
    }

    @Test
    public void everySplitSourceGetsAnIdentityInsteadOfBeingLeftToTheDefault() {
        // 这条是当初把方案判死的误解的反面：focusGain != 1 不代表不出声 —— write() 的
        // `else if (!bean.mHasFocus) requestAudioFocus(...)` 分支照样申请，且不受一次性闩约束。
        // 所以「不配 1 就没声音」不成立，别据此再把整条路退回 null。
        for (int type : SPLIT_TYPES) {
            assertNotNull("音源 " + type + " 漏了身份，会退回 SDK 默认并重新与音乐撞键", specFor(type));
        }
    }

    // ---- 音量与通话态不许被牵连 ------------------------------------------------

    @Test
    public void onlyTheGuidanceStreamsLeaveTheMediaVolumeBand() {
        // 播放属性一动就换音量带/换通道映射。两类必须钉死：
        //   · 音乐逐字段等于 SDK 默认 —— 那是今天被验证过能出声的路径；
        //   · 通知/铃声/系统音留在媒体带 —— 有些车型把通知音量调到 0，那样提示音就直接听不见了。
        // 导航/语音助手是<b>故意</b>离开媒体带的（见 guidanceStreamDeclaresTheSameUsageOnBothSides），
        // 所以这里按音源点名，而不是笼统断言「全都等于 1」。
        assertEquals("音乐播放属性必须等于 SDK 默认", 1, specFor(MUSIC).playbackUsage);
        assertEquals(2, specFor(MUSIC).playbackContentType);
        assertEquals(3, specFor(MUSIC).streamType);

        assertEquals("通知必须留在媒体音量带", 1, specFor(NOTIFICATION).playbackUsage);
        assertEquals(2, specFor(NOTIFICATION).playbackContentType);
        assertEquals("铃声必须留在媒体音量带", 1, specFor(RING).playbackUsage);
        assertEquals("系统音必须留在媒体音量带", 1, specFor(SYSTEM).playbackUsage);
        for (int type : new int[]{MUSIC, NOTIFICATION, RING, SYSTEM}) {
            assertEquals("streamType 一律保持 SDK 默认(3)，legacy 申请路径不跟着漂",
                    3, specFor(type).streamType);
        }
    }

    @Test
    public void nothingTripsTheVoiceCommunicationBranch() {
        // AudioPlayerMgr.isVoiceCommunication() 读的是播放属性（usage==2 && contentType==1）。
        // 一旦命中，SDK 会去挂 MediaSession sessionId 并准备 setMode(3) —— 那是通话链路。
        // 导航/语音助手的播放 contentType 现在就是 SPEECH(1)，所以 usage 一旦漂到 2 就会命中：
        // 必须连同<b>所有</b>覆盖取值一起扫，光测默认值等于没测。
        int[] sweep = {0, 1, 2, 3, 4, 5, 6, 11, 12, 13, 16, 21, 22, 24, -1, 999};
        for (int type : SPLIT_TYPES) {
            for (int override : sweep) {
                AudioFocusAttributionPolicy.Spec s = AudioFocusAttributionPolicy.specFor(type, override);
                assertFalse("覆盖值 " + override + " 让音源 " + type + " 命中了 SDK 通话态",
                        s.playbackUsage == 2 && s.playbackContentType == 1);
            }
        }
    }

    // ---- 不敢动的就明说不动 ----------------------------------------------------

    @Test
    public void callAudioIsDeliberatelyLeftToTheSdk() {
        // 已知残留：通话与音乐今天仍共享焦点键。
        String musicKey = AudioFocusAttributionPolicy.focusKey(specFor(MUSIC));
        for (int call : new int[]{IP_CALL, MODEM_CALL}) {
            assertNull(specFor(call));
            assertEquals("通话仍走 SDK 默认 ⇒ 与音乐同键，本次未修",
                    musicKey, AudioFocusAttributionPolicy.sdkDefaultFocusKey());
        }
        assertNull(specFor(UNDEFINED));
    }


    // ---- 播放身份必须与焦点身份一致（车机通道映射） ----------------------------

    @Test
    public void guidanceStreamDeclaresTheSameUsageOnBothSides() {
        // 车机「哪路功放通道承载这条流」的映射表整个在应用层之下，应用唯一的发言权就是 usage，
        // 而 AudioTrack 拿的是**播放**属性。只把焦点侧声明成导航、播放侧留 MEDIA，车机看到的就是
        // 一条媒体流 —— 会按媒体的映射去铺通道，走不到它留给导航的那一路。
        AudioFocusAttributionPolicy.Spec tts = specFor(6);
        assertEquals("导航播报的播放 usage 必须与焦点 usage 一致", tts.focusUsage, tts.playbackUsage);
        assertEquals("语音助手同理", specFor(3).focusUsage, specFor(3).playbackUsage);
    }

    @Test
    public void aligningGuidanceDoesNotDisturbTheSourcesThatMustStayMedia() {
        // 音乐必须逐字段等于 SDK 默认（那是今天唯一被验证过能出声的路径）；通知/铃声/系统音留在
        // 媒体音量带，否则在把通知音量调到 0 的车型上提示音直接听不见。
        assertEquals(1, specFor(MUSIC).playbackUsage);
        assertEquals(2, specFor(MUSIC).playbackContentType);
        assertEquals(1, specFor(NOTIFICATION).playbackUsage);
        assertEquals(1, specFor(RING).playbackUsage);
        assertEquals(1, specFor(SYSTEM).playbackUsage);
    }

    @Test
    public void runtimeOverrideMovesThePlaybackSideOnly() {
        // 扫通道映射时不能连带把「谁触发压低」也改掉，否则一次实验动了两个变量。
        AudioFocusAttributionPolicy.Spec d = specFor(6);
        AudioFocusAttributionPolicy.Spec o = AudioFocusAttributionPolicy.specFor(6, 22);
        assertEquals("焦点侧不许被覆盖影响", d.focusUsage, o.focusUsage);
        assertEquals(d.focusGain, o.focusGain);
        assertEquals("焦点键不许被覆盖影响（否则断音修复会跟着漂）",
                AudioFocusAttributionPolicy.focusKey(d), AudioFocusAttributionPolicy.focusKey(o));
        assertEquals(22, o.playbackUsage);
    }

    @Test
    public void overrideCannotAccidentallyTripTheCallPath() {
        // usage==2 + contentType==1 正是 AudioPlayerMgr.isVoiceCommunication() 的判据，命中就会去挂
        // MediaSession sessionId 并准备 setMode(3)。扫值时把导航播报设成 2 是唯一能真把车机音频
        // 搞乱的一步，必须在策略层挡掉而不是靠人小心。
        assertEquals("VOICE_COMMUNICATION 必须被拒",
                AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE,
                AudioFocusAttributionPolicy.acceptedGuidanceUsage(2, AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE));
        assertEquals(AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE,
                AudioFocusAttributionPolicy.acceptedGuidanceUsage(3, AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE));
        assertEquals(AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE,
                AudioFocusAttributionPolicy.acceptedGuidanceUsage(0, AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE));
        // 哨兵与非法值都不能泄漏出去：specFor 收到它们时必须回到默认身份。
        assertEquals(d2Usage(specFor(6, 0)), d2Usage(specFor(6)));
        assertEquals(d2Usage(specFor(6, -5)), d2Usage(specFor(6)));
    }

    private static int d2Usage(AudioFocusAttributionPolicy.Spec s) {
        return s.playbackUsage;
    }

    @Test
    public void noSourceMayUsePlainTransientFocusAnymore() {
        // GAIN_TRANSIENT(2) 会让 SDK 走 handleLossAudioFocus(isTransient=true) → player.pause()。
        // 音乐轨在 deep-buffer 输出上，暂停再恢复就是实测那个爆破音 + 一坨积压涌出。
        // 一律用 MAY_DUCK：SDK 对 -3 只打日志，不动播放器也不清焦点标志。
        for (int type : SPLIT_TYPES) {
            if (type == MUSIC) continue;
            assertNotEquals("用 2 会让音乐被真暂停，产生新的杂音", 2, specFor(type).focusGain);
        }
    }

    @Test
    public void theSplitStillKeepsEveryNonMusicSourceOffMusicsKey() {
        String musicKey = AudioFocusAttributionPolicy.focusKey(specFor(MUSIC));
        for (int type : SPLIT_TYPES) {
            if (type == MUSIC) continue;
            assertNotEquals(musicKey, AudioFocusAttributionPolicy.focusKey(specFor(type)));
        }
        // 覆盖只动播放侧 ⇒ 无论扫到什么值，这份「不共享」都必须保持成立。
        for (int override : new int[]{1, 12, 13, 16, 22, 24}) {
            assertEquals(musicKey, AudioFocusAttributionPolicy.sdkDefaultFocusKey());
            assertNotEquals(musicKey, AudioFocusAttributionPolicy.focusKey(
                    AudioFocusAttributionPolicy.specFor(6, override)));
        }
    }

    @Test
    public void unknownTypeValuesExpressNoOpinion() {
        for (int v : new int[]{-1, 8, 9, 15, 17, 999}) {
            assertNull("不认识的取值不要替 SDK 做决定: " + v, specFor(v));
        }
    }
}
