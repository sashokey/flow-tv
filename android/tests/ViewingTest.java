package local.flowtv.player;

import java.nio.charset.StandardCharsets;

public final class ViewingTest {
    private static void require(boolean valid) { if (!valid) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        String first = Viewing.key(456,"sample");
        require(first.equals(Viewing.key(456,"sample")));
        require(!first.equals(Viewing.key(457,"sample")));
        require(!first.equals(Viewing.key(456,"other")));
        require(Viewing.resume(300,100,500) == 300);
        require(Viewing.resume(300,400,500) == 400);
        require(Viewing.resume(999,100,500) == 100);
        require(Viewing.resume(9000000000L,0,0) == 9000000000L);
        var tracks = Viewing.options("2\t0\tEnglish\n5\t1\tРусский\n".getBytes(StandardCharsets.UTF_8));
        require(tracks.size()==2 && tracks.get(1).target()==5 && tracks.get(1).selected());
        require(tracks.get(1).label().equals("Русский"));
        require(Viewing.options(new byte[0]).isEmpty());
        require(Viewing.channels(new int[]{2,6}) == 6);
        require(Viewing.channels(new int[]{8,2}) == 8);
        require(Viewing.channels(new int[]{2,4}) == 2);
        require(Viewing.channels(new int[0]) == 2);
        System.out.println("ViewingTest passed");
    }
}
