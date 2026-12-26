package local.flowtv.player;

import java.util.List;

final class Refresh {
    private static final double TOLERANCE_HZ = 0.005;
    private static final double NTSC = 60000.0 / 1001;

    record Mode(int id, int width, int height, float hz) {
        boolean sameSize(Mode other) {
            return width == other.width && height == other.height;
        }
    }

    private Refresh() {}

    static long waitMillis(long now,long deadline) {
        return deadline == 0 ? 5000 : Math.max(0,Math.min(5000,deadline-now));
    }

    enum State { WAITING, ACTIVE, EXPIRED }

    static final class Switch {
        private static final long STABLE_MS = 180;
        private static final long LIMIT_MS = 4500;
        private final Mode target;
        private long stableSince = -1;

        Switch(Mode target) {
            this.target = target;
        }

        State check(Mode current, long elapsedMs) {
            if (!confirmed(target,current)) stableSince = -1;
            else if (stableSince < 0) stableSince = elapsedMs;
            else if (elapsedMs - stableSince >= STABLE_MS) return State.ACTIVE;
            return elapsedMs >= LIMIT_MS ? State.EXPIRED : State.WAITING;
        }
    }

    private static boolean near(double value, double target) {
        return Math.abs(value - target) < TOLERANCE_HZ;
    }

    private static double preferred(double fps) {
        if (near(fps,24000.0 / 1001) || near(fps,24) || near(fps,25)) return 50;
        if (near(fps,NTSC / 2)) return NTSC;
        if (near(fps,30)) return 60;
        return 0;
    }

    static Mode choose(double fps, Mode active, List<Mode> supported) {
        double target = preferred(fps);
        if (target == 0 || near(active.hz,target)) return active;
        for (Mode mode : supported) {
            if (active.sameSize(mode) && near(mode.hz,target)) return mode;
        }
        return active;
    }

    static boolean confirmed(Mode target, Mode active) {
        return target.id == active.id && target.sameSize(active) && near(target.hz,active.hz);
    }
}
