package local.flowtv.player;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLHandshakeException;
import java.nio.charset.StandardCharsets;

public final class ExchangeTest {
    private static void retrySignals() throws Exception {
        int[] calls={0};
        byte[] response=Exchange.retry(() -> {
            if (++calls[0]==1) throw new SocketTimeoutException();
            if (calls[0]==2) return read("",204);
            return read("HTTP/1.1 204 No Content\r\n\r\n",204);
        });
        if (response.length!=0 || calls[0]!=3) throw new AssertionError("signal not recovered");
        for (IOException failure : new IOException[]{new ProtocolException(),new SSLHandshakeException("identity")}) {
            calls[0]=0;
            try {
                Exchange.retry(() -> {calls[0]++;throw failure;});
                throw new AssertionError("accepted permanent failure");
            } catch (IOException expected) {
                if (expected!=failure || calls[0]!=1) throw new AssertionError("retried permanent failure");
            }
        }
        calls[0]=0;
        try {
            Exchange.retry(() -> {calls[0]++;throw new EOFException();});
            throw new AssertionError("persistent failure ignored");
        } catch (EOFException expected) {
            if (calls[0]!=3) throw new AssertionError("unbounded retry");
        }
    }
    static byte[] read(String data, int expected) throws IOException {
        return Exchange.response(new ByteArrayInputStream(data.getBytes(StandardCharsets.US_ASCII)), expected);
    }
    public static void main(String[] args) throws Exception {
        retrySignals();
        try {
            read("",204);
            throw new AssertionError("missing response accepted");
        } catch (EOFException expected) {}
        for (String status : new String[]{"403 Forbidden","412 Precondition Failed","302 Redirect"}) {
            try {
                read("HTTP/1.1 "+status+"\r\n\r\n",204);
                throw new AssertionError("rejected session accepted");
            } catch (ProtocolException expected) {}
        }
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
