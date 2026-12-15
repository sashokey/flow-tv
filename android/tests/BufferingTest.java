package local.flowtv.player;

import static local.flowtv.player.Buffering.State.*;

public final class BufferingTest {
    public static void main(String[] args) {
        Buffering loading = new Buffering();
        if (!loading.update(STARTING)) throw new AssertionError("initial wait");
        if (loading.update(READY)) throw new AssertionError("first frame");
        if (loading.update(STALLED)) throw new AssertionError("brief stall");
        if (loading.update(READY)) throw new AssertionError("recovered");
        if (loading.update(STALLED)) throw new AssertionError("separate stall");
        if (!loading.update(STALLED)) throw new AssertionError("sustained stall");
        if (loading.update(PAUSED)) throw new AssertionError("paused");
        if (loading.update(STALLED)) throw new AssertionError("resume");
        if (!loading.update(STARTING)) throw new AssertionError("replacement");
        System.out.println("BufferingTest passed");
    }
}
