package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;

final class Exchange implements Closeable {
    private final LaunchLink launch;
    private final SSLSocket socket;
    private static final int TIMEOUT = 12000;
    private static final int SIGNAL_TIMEOUT = 3000;
    private static final int MAX_ATTEMPTS = 3;
    static final long STARTUP_MS = 45000;

    interface Request<T> {
        T send() throws IOException, GeneralSecurityException;
    }

    static final class InvalidStartupReply extends ProtocolException {
        private static final long serialVersionUID = 1L;
    }

    record Reply(byte[] data,@Nullable String playback,@Nullable String startup,String title) {
        boolean opened() throws ProtocolException {
            if ("started".equals(playback)) return true;
            if ("pending".equals(playback)) return false;
            throw new ProtocolException();
        }
        long startupMillis() throws ProtocolException {
            if (startup == null || !startup.matches("[1-9][0-9]{0,4}")) throw new InvalidStartupReply();
            long millis = Long.parseLong(startup);
            if (millis > STARTUP_MS) throw new InvalidStartupReply();
            return millis;
        }
    }

    static boolean transientFailure(IOException error) {
        return !(error instanceof ProtocolException || error instanceof SSLHandshakeException ||
                error instanceof SSLPeerUnverifiedException ||
                error instanceof InterruptedIOException && !(error instanceof SocketTimeoutException));
    }

    static <T> T retry(Request<T> request) throws IOException, GeneralSecurityException {
        for (int attempt=1;;attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try {
                return request.send();
            } catch (IOException error) {
                if (!transientFailure(error) || attempt>=MAX_ATTEMPTS) throw error;
            }
            try {
                Thread.sleep(250L*attempt);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }

    private static final class Pin implements X509TrustManager {
        private final String expected;
        Pin(String expected) { this.expected = expected; }
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            throw new CertificateException();
        }
        public void checkServerTrusted(X509Certificate @Nullable [] chain, String auth) throws CertificateException {
            if (chain == null || chain.length != 1) throw new CertificateException();
            chain[0].checkValidity();
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                if (!expected.equals(LaunchLink.encode(digest))) throw new CertificateException();
            } catch (GeneralSecurityException error) {
                throw new CertificateException(error);
            }
        }
    }

    Exchange(LaunchLink launch) throws GeneralSecurityException, IOException {
        this.launch = launch;
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new X509TrustManager[]{new Pin(launch.certificate)}, null);
        socket = (SSLSocket)context.getSocketFactory().createSocket();
    }

    void open(String method, String resource, int length) throws IOException {
        open(method, resource, length, TIMEOUT);
    }

    void post(String resource, int length) throws IOException {
        open("POST",resource,length,SIGNAL_TIMEOUT);
    }

    void metadata(int length,int failures) throws IOException {
        int timeout = Math.min(TIMEOUT,SIGNAL_TIMEOUT + 500 * failures);
        open("POST","metadata",length,timeout);
    }

    private void open(String method, String resource, int length, int timeout) throws IOException {
        URI url = URI.create(launch.base() + resource);
        socket.connect(new InetSocketAddress(url.getHost(), url.getPort()), timeout);
        socket.setSoTimeout(timeout);
        socket.startHandshake();
        String headers = method + " " + url.getRawPath() + " HTTP/1.1\r\nHost: " + url.getAuthority()
                + "\r\nContent-Length: " + length + "\r\nConnection: close\r\n\r\n";
        send(headers.getBytes(StandardCharsets.US_ASCII));
    }

    byte[] certificate() throws IOException, GeneralSecurityException {
        return socket.getSession().getPeerCertificates()[0].getEncoded();
    }

    void send(byte[] data) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(data);
        out.flush();
    }

    byte[] receive(int expected) throws IOException {
        return response(socket.getInputStream(), expected);
    }

    Reply reply(int expected) throws IOException {
        return parse(socket.getInputStream(),expected);
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        while (data.size() < 2048) {
            int b = in.read();
            if (b<0) throw new EOFException();
            if (b == '\r') {
                int next=in.read();
                if (next<0) throw new EOFException();
                if (next=='\n') return data.toString("US-ASCII");
            }
            if (b < 32 || b > 126) throw new ProtocolException();
            data.write(b);
        }
        throw new ProtocolException();
    }

    static byte[] response(InputStream in, int expected) throws IOException {
        return parse(in,expected).data();
    }

    static Reply parse(InputStream in,int expected) throws IOException {
        String status=line(in);
        if (!status.startsWith("HTTP/1.1 " + expected + " ")) {
            if (status.matches("HTTP/1\\.1 (408|429|50[0234]) .*")) throw new IOException();
            throw new ProtocolException();
        }
        int length = -1;
        @Nullable String playback = null;
        @Nullable String startup = null;
        @Nullable String title = null;
        for (int i = 0; i < 32; i++) {
            String row = line(in);
            if (row.isEmpty()) {
                if (expected == 204 && length <= 0) return new Reply(new byte[0],playback,startup,title == null ? "" : title);
                if (length <= 0 || expected != 200) throw new ProtocolException();
                byte[] data = new byte[length];
                new java.io.DataInputStream(in).readFully(data);
                return new Reply(data,playback,startup,title == null ? "" : title);
            }
            int colon = row.indexOf(':');
            if (colon < 1) throw new ProtocolException();
            String key = row.substring(0, colon);
            if (!key.equals(key.trim())) throw new ProtocolException();
            if (key.equalsIgnoreCase("Transfer-Encoding") || key.equalsIgnoreCase("Location")) throw new ProtocolException();
            if (key.equalsIgnoreCase("Flow-Title")) {
                if (title != null) throw new ProtocolException();
                String value = row.substring(colon + 1).trim();
                if (!value.matches("[a-zA-Z0-9_-]{1,1536}")) throw new ProtocolException();
                try {
                    byte[] bytes = java.util.Base64.getUrlDecoder().decode(value);
                    title = new String(bytes,StandardCharsets.UTF_8);
                    if (!java.util.Arrays.equals(bytes,title.getBytes(StandardCharsets.UTF_8)) ||
                            title.contains("/") || title.indexOf(0) >= 0) throw new ProtocolException();
                } catch (IllegalArgumentException invalid) {
                    throw new ProtocolException();
                }
            }
            if (key.equalsIgnoreCase("Flow-Playback")) {
                if (playback != null) throw new ProtocolException();
                playback = row.substring(colon + 1).trim();
            }
            if (key.equalsIgnoreCase("Flow-Startup-Ms")) {
                if (startup != null) throw new ProtocolException();
                startup = row.substring(colon + 1).trim();
            }
            if (key.equalsIgnoreCase("Content-Length")) {
                String value = row.substring(colon + 1).trim();
                if (length >= 0 || !value.matches("[0-9]{1,5}")) throw new ProtocolException();
                length = Integer.parseInt(value);
                if (length > 32768) throw new ProtocolException();
            }
        }
        throw new ProtocolException();
    }
    public void close() throws IOException { socket.close(); }
}
