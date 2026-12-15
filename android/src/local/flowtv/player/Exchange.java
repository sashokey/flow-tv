package local.flowtv.player;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;

final class Exchange implements Closeable {
    private final LaunchLink launch;
    private final SSLSocket socket;
    private static final int TIMEOUT = 12000;

    private static final class Pin implements X509TrustManager {
        private final String expected;
        Pin(String expected) { this.expected = expected; }
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            throw new CertificateException();
        }
        public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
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
        URI url = URI.create(launch.base() + resource);
        socket.connect(new InetSocketAddress(url.getHost(), url.getPort()), TIMEOUT);
        socket.setSoTimeout(TIMEOUT);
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

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        while (data.size() < 2048) {
            int b = in.read();
            if (b == '\r' && in.read() == '\n') return data.toString("US-ASCII");
            if (b < 32 || b > 126) throw new IOException();
            data.write(b);
        }
        throw new IOException();
    }

    static byte[] response(InputStream in, int expected) throws IOException {
        if (!line(in).startsWith("HTTP/1.1 " + expected + " ")) throw new IOException();
        int length = -1;
        for (int i = 0; i < 32; i++) {
            String row = line(in);
            if (row.isEmpty()) {
                if (expected == 204 && length <= 0) return new byte[0];
                if (length <= 0 || expected != 200) throw new IOException();
                byte[] data = new byte[length];
                new java.io.DataInputStream(in).readFully(data);
                return data;
            }
            int colon = row.indexOf(':');
            if (colon < 1) throw new IOException();
            String key = row.substring(0, colon);
            if (key.equalsIgnoreCase("Transfer-Encoding") || key.equalsIgnoreCase("Location")) throw new IOException();
            if (key.equalsIgnoreCase("Content-Length")) {
                String value = row.substring(colon + 1).trim();
                if (length >= 0 || !value.matches("[0-9]{1,5}")) throw new IOException();
                length = Integer.parseInt(value);
                if (length > 32768) throw new IOException();
            }
        }
        throw new IOException();
    }
    public void close() throws IOException { socket.close(); }
}
