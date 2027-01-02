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
    private static boolean playback(String fields) throws IOException {
        String text = "HTTP/1.1 204 No Content\r\n" + fields + "\r\n";
        return Exchange.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)),204).opened();
    }

    private static void playbackState() throws IOException {
        String started = "Flow-Playback: started\r\n";
        String pending = "flow-playback: pending\r\n";
        if (!playback(started) || playback(pending)) throw new AssertionError("incorrect state");
        for (String invalid : new String[]{"",started+pending,pending+started,started+started,
                "Flow-Playback: invalid\r\n","Flow-Playback: started, pending\r\n",
                started+"Flow-Playback : pending\r\n"}) {
            try {
                playback(invalid);
                throw new AssertionError("unverified playback");
            } catch (ProtocolException expected) {}
        }
    }

    private static long startup(String fields) throws IOException {
        String text = "HTTP/1.1 200 OK\r\nContent-Length: 1\r\n" + fields + "\r\nx";
        return Exchange.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)),200).startupMillis();
    }

    private static void startupBudget() throws IOException {
        String issued = "Flow-Startup-Ms: 45000\r\n";
        if (startup(issued) != 45000 || startup("flow-startup-ms: 1\r\n") != 1)
            throw new AssertionError("incorrect budget");
        for (String invalid : new String[]{issued+issued,issued+"flow-startup-ms: 1\r\n"}) {
            try {
                startup(invalid);
                throw new AssertionError("invalid budget");
            } catch (ProtocolException expected) {}
        }
        for (String field : new String[]{"","Flow-Startup-Ms: 0\r\n","Flow-Startup-Ms: -2\r\n",
                "Flow-Startup-Ms: 45001\r\n","Flow-Startup-Ms: 1.5\r\n","Flow-Startup-Ms: 999999999999\r\n"}) {
            try {
                startup(field);
                throw new AssertionError("unverified startup details");
            } catch (Exchange.InvalidStartupReply rejected) {
                if (Exchange.transientFailure(rejected)) throw new AssertionError("permanent reply retried");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        String duplicate="Flow-Title: QQ\r\nFlow-Title: Qg\r\n";
        try {
            read("HTTP/1.1 200 OK\r\nContent-Length: 1\r\n"+duplicate+"\r\nx",200);
            throw new AssertionError("ambiguous movie title");
        } catch (ProtocolException expected) {}
        String name="Глава 2 🎞.mkv";
        String field="Flow-Title: "+LaunchLink.encode(name.getBytes(StandardCharsets.UTF_8))+"\r\n";
        String message="HTTP/1.1 200 OK\r\nContent-Length: 1\r\n"+field+"\r\nx";
        if (!Exchange.parse(new ByteArrayInputStream(message.getBytes(StandardCharsets.US_ASCII)),200)
                .title().equals(name)) throw new AssertionError("incorrect title");
        retrySignals();
        playbackState();
        startupBudget();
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
