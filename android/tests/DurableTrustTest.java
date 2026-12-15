package local.flowtv.player;
import java.io.File;
public final class DurableTrustTest {
    public static void main(String[] args) {
        File path = new File(args[0],"store");
        DurableTrust storage = new DurableTrust(path);
        if (!storage.load().isEmpty()) throw new AssertionError();
        if (!storage.save("first") || !new DurableTrust(path).load().equals("first")) throw new AssertionError();
        if (!storage.save("second") || !new DurableTrust(path).load().equals("second")) throw new AssertionError();
        if (new DurableTrust(new File(path,"invalid")).save("ignored")) throw new AssertionError();
        if (!storage.load().equals("second")) throw new AssertionError();
        System.out.println("DurableTrustTest passed");
    }
}
