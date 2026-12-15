package local.flowtv.player;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public final class ExchangeTest {
    static byte[] read(String data, int expected) throws Exception {
        return Exchange.response(new ByteArrayInputStream(data.getBytes(StandardCharsets.US_ASCII)), expected);
    }
    public static void main(String[] args) throws Exception {
        String ok = "HTTP/1.1 204 No Content\r\n\r\n";
        if (read(ok,204).length != 0) throw new AssertionError();
        String metadata = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}";
        if (read(metadata,200).length != 2) throw new AssertionError();
        for (String invalid : new String[]{metadata.replace("200", "302"),
                metadata.replace("2\r\n", "3\r\n"), metadata.replace("2\r\n", "5000000\r\n"),
                metadata.replace("Content-Length", "Content-Length: 2\r\nContent-Length"),
                metadata.replace("Content-Length", "Transfer-Encoding: chunked\r\nContent-Length")}) {
            try {
                read(invalid,200);
                throw new AssertionError("invalid HTTPS response");
            } catch (java.io.IOException expected) {}
        }
        System.out.println("ExchangeTest passed");
    }
}
