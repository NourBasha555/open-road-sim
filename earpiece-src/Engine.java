package com.saif.earpiece;

/**
 * The routing decision, in plain Java with no Android types, so the same code
 * that runs on the phone can be exercised on a desktop JVM by EngineTest.
 *
 * The service reads the phone's audio state into an {@link In}, calls
 * {@link #step(In)}, and applies the returned {@link Out} to the AudioManager.
 *
 * 1.8 rules:
 * - A call or a voice session that belongs to another app (Gemini, Assistant,
 *   WhatsApp call, a phone call) is never ours: the app lets go of the mode, the
 *   route and the silent keep-alive track, and stays out for {@link #SESSION_HOLD_MS}
 *   after the last sign of it, so it cannot grab the route between two turns.
 * - Another app holding the microphone while something plays is a two-way session
 *   as well (a voice assistant that records on the ordinary mic and answers on the
 *   media stream). The app stays out of that too, for {@link #REC_PLAY_HOLD_MS}.
 * - 1.7 only released the mic on the first poll after a recording appeared. If the
 *   app was already routing when the other app started recording, it re-engaged on
 *   the next poll and held call mode for the whole session, which pulled the other
 *   app's voice into the earpiece and silenced its microphone. That is the bug 1.8
 *   fixes: the session test above is checked before any engagement.
 */
final class Engine {

    static final int STATE_OFF = 0;
    static final int STATE_ROUTE = 1;
    static final int STATE_WAIT = 2;
    static final int STATE_MIC_FREE = 3;
    static final int STATE_STAND_ASIDE = 4;

    /** Kept in call mode this long after the sound stops, so short gaps do not flap. */
    static final long GRACE_MS = 700L;
    /** Stay out of the way this long after the last sign of somebody else's voice session. */
    static final long SESSION_HOLD_MS = 45000L;
    /** Stay out of the way this long after a recording that overlapped playback. */
    static final long REC_PLAY_HOLD_MS = 8000L;

    /** What the phone's audio state looks like this poll. */
    static final class In {
        /** Another app is in a call: MODE_IN_CALL, a foreign MODE_IN_COMMUNICATION, or a call-type capture. */
        boolean callSession;
        /** Another app is playing voice-communication or assistant audio. */
        boolean voicePlay;
        /** Another app is playing anything else (media, game, unknown). */
        boolean playing;
        /** Another app is capturing the microphone. */
        boolean recording;
        /** AudioManager.isMusicActive(). */
        boolean musicActive;
        long now;
        /** Manual "free the mic" pause set from the app or the notification. */
        long micFreeUntil;
    }

    /** What the service should do with the AudioManager this poll. */
    static final class Out {
        boolean engage;
        boolean disengage;
        boolean leaveMode;
        int state;
        boolean standAside;
    }

    private boolean engaged;
    private boolean modeOwned;
    private boolean recRelease;
    private boolean prevRec;
    private long handsOffUntil;
    private long lastPlaybackAt = -1000000L;
    private int blindEngages;

    boolean engaged() {
        return engaged;
    }

    boolean modeOwned() {
        return modeOwned;
    }

    long handsOffUntil() {
        return handsOffUntil;
    }

    /** Forget everything the previous run held. */
    void reset() {
        engaged = false;
        modeOwned = false;
        recRelease = false;
        prevRec = false;
        handsOffUntil = 0L;
        lastPlaybackAt = -1000000L;
        blindEngages = 0;
    }

    /** Give up the route right now (the user pressed the mic button). */
    void release() {
        engaged = false;
        modeOwned = false;
    }

    Out step(In in) {
        Out o = new Out();
        long now = in.now;

        boolean twoWay = in.recording && (in.playing || in.voicePlay);
        boolean session = in.callSession || in.voicePlay || twoWay;

        if (in.callSession || in.voicePlay) {
            handsOffUntil = Math.max(handsOffUntil, now + SESSION_HOLD_MS);
        }
        if (twoWay) {
            handsOffUntil = Math.max(handsOffUntil, now + REC_PLAY_HOLD_MS);
        }

        if (session || now < handsOffUntil) {
            // Somebody else is having a voice session. Drop everything of ours and
            // touch nothing: the mode and the route are theirs.
            if (engaged) {
                engaged = false;
                o.disengage = true;
            }
            if (modeOwned) {
                modeOwned = false;
                o.leaveMode = true;
            }
            prevRec = in.recording;
            recRelease = false;
            o.standAside = true;
            o.state = STATE_STAND_ASIDE;
            return o;
        }

        if (in.playing) {
            lastPlaybackAt = now;
        }

        // A recording that starts while we hold the call mode: let go now, and stay
        // out of the way until that recording has finished.
        if (engaged && in.recording && !prevRec) {
            recRelease = true;
        }
        if (!in.recording) {
            recRelease = false;
        }
        prevRec = in.recording;

        boolean want = in.playing || (now - lastPlaybackAt) < GRACE_MS;

        // If the playback list never names another app but the system says music is
        // playing, believe the system: engage, and if that keeps happening stop
        // trusting the list and stay engaged like 1.5 did.
        if (!want && !engaged && !in.recording && now >= in.micFreeUntil && in.musicActive) {
            want = true;
            blindEngages++;
            if (blindEngages >= 2) {
                lastPlaybackAt = now + 3600000L;
            }
        }
        if (in.playing) {
            blindEngages = 0;
        }

        if (recRelease || in.recording || now < in.micFreeUntil) {
            want = false;
        }

        if (want) {
            if (!engaged) {
                engaged = true;
                modeOwned = true;
                o.engage = true;
            }
            o.state = STATE_ROUTE;
        } else {
            if (engaged) {
                engaged = false;
                o.disengage = true;
            }
            if (modeOwned) {
                modeOwned = false;
                o.leaveMode = true;
            }
            o.state = (now < in.micFreeUntil) ? STATE_MIC_FREE : STATE_WAIT;
        }
        return o;
    }
}
