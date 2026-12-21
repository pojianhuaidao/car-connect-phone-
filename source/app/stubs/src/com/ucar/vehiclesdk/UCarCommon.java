package com.ucar.vehiclesdk;

/**
 * COMPILE-TIME ONLY — this is not the SDK's source, it is a signature stub.
 *
 * <p>MiAuto compiles against {@code stubs/icar-sdk-stubs.jar} ({@code compileOnly}, never packaged)
 * and runs against the vendor's {@code icar-sdk.dex}, which is injected as an extra classes dex at the
 * end of the build (see the {@code injectIccoaDex} task). Nothing here executes.
 *
 * <p><b>Why this file exists at all:</b> the shipped stub jar exposes only a no-argument constructor
 * for {@code UCarCommon.AudioAttributes}, so the real SDK constructors could not be called from
 * Kotlin/Java at all — which is what forced {@code getAudioAttributesByType()} to return {@code null}.
 * This file re-declares that one nested class with the vendor's actual signatures so
 * {@code rebuild-audio-attributes.sh} can refresh a single entry inside the jar.
 *
 * <p><b>Every member below is copied from decompiling the shipped dex</b>
 * ({@code com/ucar/vehiclesdk/UCarCommon.java}, class {@code AudioAttributes}) — a stub that drifts
 * from the real class compiles fine and then dies with {@code NoSuchMethodError} at run time, which is
 * the one failure mode a signature stub exists to prevent.
 * {@code rebuild-audio-attributes.sh} holds that same list as an explicit expectation and refuses to
 * write the jar unless the compiled class matches it; it does <i>not</i> re-decompile the dex, so
 * after an SDK upgrade the list has to be re-checked by hand.
 *
 * <p><b>The no-argument constructor the old jar declared has been dropped on purpose:</b> the real
 * class has no such constructor. It was dead weight (nothing referenced it) and a trap — code that
 * used it would have compiled and then crashed on the first call.
 *
 * <p><b>Only the nested {@code UCarCommon$AudioAttributes.class} produced from this file is written
 * back into the jar.</b> The outer {@code UCarCommon.class} — which carries every other nested type
 * the SDK exposes — must keep coming from the original jar, and the rebuild script refuses to update
 * anything else.
 */
public class UCarCommon {

    public static class AudioAttributes {

        // Focus-change values reported back through IccoaListener.onAudioFocusChanged. Not the same
        // thing as focusGain, which is a *request* hint handed to AudioFocusRequest.Builder.
        //
        // Deliberately NOT `final`, and assigned in a static block, exactly as the original stub entry
        // has them: this is the shape the rest of the jar uses, and matching it keeps the diff to the
        // constructors we actually came here to add. Nothing in MiAuto reads these fields — see below.
        //
        // Do NOT start referencing them from app code. At run time the fields belong to the vendor's
        // class, and a `static final int` constant that javac would have inlined from a real SDK jar is
        // instead emitted as a field read against a dex field that may never have been assigned (i.e.
        // reads back 0). Use android.media.AudioManager.AUDIOFOCUS_GAIN / _GAIN_TRANSIENT /
        // _GAIN_TRANSIENT_MAY_DUCK for focusGain: framework constants, inlined as literals at compile
        // time, so no stub and no SDK field is involved at run time.
        public static int AUDIOFOCUS_PRE_REQUEST;
        public static int AUDIOFOCUS_GAIN;
        public static int AUDIOFOCUS_LOSS;
        public static int AUDIOFOCUS_LOSS_TRANSIENT;
        public static int AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
        public static int AUDIOFOCUS_REQUEST_FAILED;
        public static int AUDIOFOCUS_ABANDONED;

        static {
            AUDIOFOCUS_PRE_REQUEST = 0;
            AUDIOFOCUS_GAIN = 1;
            AUDIOFOCUS_LOSS = -1;
            AUDIOFOCUS_LOSS_TRANSIENT = -2;
            AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3;
            AUDIOFOCUS_REQUEST_FAILED = -4;
            AUDIOFOCUS_ABANDONED = -5;
        }

        private final android.media.AudioAttributes audioAttributes;
        private final android.media.AudioAttributes focusAudioAttributes;
        private final int focusGain;
        private final int streamType;

        /**
         * Playback and focus attributes are the same object; the SDK's own default is built this way
         * ({@code AudioPlayerMgr.createPlayer} uses usage=1/contentType=2, focusGain=1, streamType=3).
         */
        public AudioAttributes(android.media.AudioAttributes audioAttributes,
                               int focusGain,
                               int streamType) {
            this.audioAttributes = audioAttributes;
            this.focusAudioAttributes = audioAttributes;
            this.focusGain = focusGain;
            this.streamType = streamType;
        }

        /**
         * Lets the AudioTrack be built from one set of attributes while focus is requested with
         * another. Unused today — kept because the real class has it and a partial stub invites the
         * next reader to guess at what else is missing.
         */
        public AudioAttributes(android.media.AudioAttributes audioAttributes,
                               android.media.AudioAttributes focusAudioAttributes,
                               int focusGain,
                               int streamType) {
            this.audioAttributes = audioAttributes;
            this.focusAudioAttributes = focusAudioAttributes;
            this.focusGain = focusGain;
            this.streamType = streamType;
        }

        public android.media.AudioAttributes getAudioAttributes() {
            return audioAttributes;
        }

        /** Drives the focus-state key together with {@link #getFocusGain()} — see the notes in
         *  {@code AudioFocusAttributionPolicy}. */
        public android.media.AudioAttributes getAudioFocusAudioAttributes() {
            return focusAudioAttributes;
        }

        public int getFocusGain() {
            return focusGain;
        }

        public int getStreamType() {
            return streamType;
        }
    }
}
