package de.danoeh.antennapod.event;

public class AdSkipStateEvent {
    public static final int STATE_NONE = 0;
    public static final int STATE_ASK = 1;
    public static final int STATE_UNDO = 2;

    public final int state;
    public final int kind;
    public final long lengthMs;

    public AdSkipStateEvent(int state, int kind, long lengthMs) {
        this.state = state;
        this.kind = kind;
        this.lengthMs = lengthMs;
    }

    public static AdSkipStateEvent none() {
        return new AdSkipStateEvent(STATE_NONE, 0, 0);
    }
}
