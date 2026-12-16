package de.danoeh.antennapod.event;

public class AdSkipActionEvent {
    public static final int ACTION_SKIP = 0;
    public static final int ACTION_UNDO = 1;
    public static final int ACTION_AD_HERE = 2;

    public final int action;

    public AdSkipActionEvent(int action) {
        this.action = action;
    }
}
