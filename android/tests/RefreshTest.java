package local.flowtv.player;

import java.util.List;

public final class RefreshTest {
    private static final Refresh.Mode FILM = new Refresh.Mode(1,1920,1080,59.94006f);
    private static final Refresh.Mode PAL = new Refresh.Mode(3,1920,1080,50);
    private static final Refresh.Mode VIDEO = new Refresh.Mode(2,1920,1080,60);
    private static final Refresh.Mode UHD = new Refresh.Mode(4,3840,2160,50);
    private static final List<Refresh.Mode> MODES = List.of(UHD,VIDEO,PAL,FILM);

    private RefreshTest() {}

    private static void expect(Refresh.Mode expected, double fps, Refresh.Mode active, List<Refresh.Mode> modes) {
        Refresh.Mode result = Refresh.choose(fps,active,modes);
        if (!result.equals(expected)) throw new AssertionError(fps + " selected " + result);
    }

    public static void main(String[] args) {
        if (Refresh.waitMillis(1000,0) != 5000 || Refresh.waitMillis(1000,7500) != 5000
                || Refresh.waitMillis(1000,1250) != 250 || Refresh.waitMillis(1250,1250) != 0
                || Refresh.waitMillis(1251,1250) != 0) throw new AssertionError("display wait");
        for (double fps : new double[]{24000.0/1001,23.976,24,25}) expect(PAL,fps,FILM,MODES);
        expect(FILM,30000.0/1001,VIDEO,MODES);
        expect(FILM,29.97,PAL,MODES);
        expect(VIDEO,30,FILM,MODES);
        expect(VIDEO,30,VIDEO,MODES);
        expect(FILM,24,FILM,List.of(UHD,FILM));
        expect(PAL,25,PAL,List.of());
        for (double fps : new double[]{0,-1,Double.NaN,Double.POSITIVE_INFINITY,26,50,59.94,60}) {
            expect(FILM,fps,FILM,MODES);
        }
        if (Refresh.confirmed(VIDEO,FILM) || Refresh.confirmed(PAL,UHD)) throw new AssertionError();
        if (!Refresh.confirmed(FILM,FILM)) throw new AssertionError();
        Refresh.Switch attempt = new Refresh.Switch(PAL);
        if (attempt.check(FILM,0) != Refresh.State.WAITING) throw new AssertionError();
        if (attempt.check(PAL,400) != Refresh.State.WAITING) throw new AssertionError();
        if (attempt.check(FILM,460) != Refresh.State.WAITING) throw new AssertionError();
        if (attempt.check(PAL,660) != Refresh.State.WAITING) throw new AssertionError();
        if (attempt.check(PAL,839) != Refresh.State.WAITING) throw new AssertionError();
        if (attempt.check(PAL,840) != Refresh.State.ACTIVE) throw new AssertionError();
        if (new Refresh.Switch(PAL).check(FILM,4500) != Refresh.State.EXPIRED) throw new AssertionError();
    }
}
