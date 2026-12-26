package local.flowtv.player;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class SourceSpec implements AutoCloseable {
    private static final String[] TYPES = {"video/x-matroska", "video/mp4", "video/webm",
            "video/quicktime", "video/x-msvideo", "video/mp2t", "video/mpeg"};
    private static final int BLOCK = 65536;
    final String url;
    final String sha;
    final String ca;
    final String proof;
    final long length;
    final long start;
    final long end;
    private final LaunchLink launch;
    private final String resource;
    private final Lease lease = new Lease(System.nanoTime());

    static final class Lease {
        private static final long GRACE = TimeUnit.SECONDS.toNanos(60);
        private long confirmed;

        Lease(long now) { confirmed = now; }
        void confirm(long now) { confirmed = now; }
        boolean expired(IOException error,long now) {
            return !Exchange.transientFailure(error) || now-confirmed>=GRACE;
        }
    }

    static final class Metadata {
        final String proof, mime, resource, digest;
        final long length, start, end;

        Metadata(ByteBuffer data) {
            digest = hex(data);
            length = data.getLong();
            start = data.getLong();
            end = data.getLong();
            int type = data.get();
            if (length < 6L * BLOCK || start < 0 || (end != 0 && end <= start)
                    || (end == 0 && start != 0) || type <= 0 || type > TYPES.length) throw new SecurityException();
            mime = TYPES[type - 1];
            resource = hex(data);
            StringJoiner verification = new StringJoiner(",");
            long next = 0;
            for (int i = 0; i < 6; i++) {
                long offset = data.getLong();
                if (offset < next || offset > length - BLOCK) throw new SecurityException();
                verification.add(offset + "_" + hex(data));
                next = offset + BLOCK;
            }
            proof = verification.toString();
        }
    }

    private static String hex(ByteBuffer data) {
        StringBuilder text = new StringBuilder(64);
        for (int i = 0; i < 32; i++) {
            int value = Byte.toUnsignedInt(data.get());
            text.append(Character.forDigit(value >> 4, 16)).append(Character.forDigit(value & 15, 16));
        }
        return text.toString();
    }

    static Metadata decode(byte[] bytes, String session) {
        if (bytes.length != 346 || bytes[0] != 1) throw new SecurityException();
        ByteBuffer data = ByteBuffer.wrap(bytes);
        data.get();
        byte[] binding = new byte[16];
        data.get(binding);
        if (!LaunchLink.encode(binding).equals(session)) throw new SecurityException();
        return new Metadata(data);
    }

    static SourceSpec resolve(LaunchLink link,byte[] proof,File cache,RemoteRequest request,LongSupplier remaining)
            throws GeneralSecurityException, IOException {
        if (link.action != LaunchLink.PLAY || proof.length != 32) throw new SecurityException();
        Response response = request.fetch(remaining,failures -> metadata(link,proof,request,failures));
        return new SourceSpec(link,response.info(),response.certificate(),cache);
    }

    private record Response(Metadata info, byte[] certificate) {}

    private static Response metadata(LaunchLink link,byte[] proof,RemoteRequest request,int failures)
            throws GeneralSecurityException,IOException {
        try (Exchange channel = new Exchange(link)) {
            request.attach(channel);
            channel.metadata(proof.length,failures);
            channel.send(proof);
            Metadata info = decode(channel.receive(200), link.session);
            return new Response(info,channel.certificate());
        }
    }

    private SourceSpec(LaunchLink link, Metadata info, byte[] certificate, File cache) throws IOException {
        launch = link;
        resource = info.resource;
        url = link.base() + resource;
        length = info.length;
        start = info.start;
        end = info.end;
        proof = info.proof;
        sha = info.digest;
        File trust = File.createTempFile("flow-", ".pem", cache);
        ca = trust.getAbsolutePath();
        try {
            String encoded = Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(certificate);
            String pem = "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----\n";
            Files.write(trust.toPath(), pem.getBytes(StandardCharsets.US_ASCII));
        } catch (IOException error) {
            Files.deleteIfExists(trust.toPath());
            throw error;
        }
    }

    void started(RemoteRequest request) throws IOException, GeneralSecurityException {
        signal(launch,resource + "/started",request);
        lease.confirm(System.nanoTime());
    }

    void heartbeat(RemoteRequest request) throws IOException, GeneralSecurityException {
        try {
            Exchange.retry(() -> signal(launch,resource + "/heartbeat",request));
            lease.confirm(System.nanoTime());
        } catch (IOException error) {
            if (lease.expired(error,System.nanoTime())) throw error;
        }
    }

    private static byte[] signal(LaunchLink launch,String path,RemoteRequest reply)
            throws IOException, GeneralSecurityException {
        try (Exchange channel = new Exchange(launch)) {
            reply.attach(channel);
            channel.post(path,0);
            return channel.receive(204);
        } finally {
            reply.detach();
        }
    }

    Closeable notification(RemoteRequest reply) {
        LaunchLink sender = launch;
        String path = resource + "/stop";
        return () -> stop(sender,path,reply);
    }

    private static void stop(LaunchLink sender,String path,RemoteRequest reply) throws IOException {
        try {
            signal(sender,path,reply);
        } catch (GeneralSecurityException error) {
            throw new IOException(error);
        }
    }

    @Override public void close() throws IOException {
        Files.deleteIfExists(new File(ca).toPath());
    }
}
