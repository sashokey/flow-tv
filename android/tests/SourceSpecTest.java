package local.flowtv.player;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class SourceSpecTest {
    private static void reject(byte[] data, String session) {
        try {
            SourceSpec.decode(data, session);
            throw new AssertionError("invalid metadata");
        } catch (SecurityException expected) {}
    }
    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Path.of(args[0]));
        String session = LaunchLink.encode(Arrays.copyOfRange(data, 1, 17));
        SourceSpec.Metadata info = SourceSpec.decode(data, session);
        if (info.length != 700000 || info.start != 0 || info.end != 0 ||
            !info.mime.equals("video/x-matroska") || info.proof.split(",").length != 6) throw new AssertionError();
        reject(data, session+"mismatch");
        reject(Arrays.copyOf(data, data.length-1), session);
        reject(ByteBuffer.wrap(data.clone()).putLong(146, 23).array(), session);
        reject(ByteBuffer.wrap(data.clone()).putLong(57, 300).array(), session);
        reject(ByteBuffer.wrap(data.clone()).putLong(49, 0).array(), session);
        reject(ByteBuffer.wrap(data.clone()).putLong(106, Long.MAX_VALUE).array(), session);
        reject(ByteBuffer.wrap(data.clone()).put(73, (byte)99).array(), session);
        System.out.println("SourceSpecTest passed");
    }
}
