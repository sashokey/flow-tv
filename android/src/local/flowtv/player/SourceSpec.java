package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.net.ProtocolException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;

final class SourceSpec implements AutoCloseable {
    static final long HEARTBEAT_MS = TimeUnit.SECONDS.toMillis(20);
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
        synchronized void confirm(long now) {
            if (now-confirmed > 0) confirmed = now;
        }
        synchronized boolean expired(IOException error,long now) {
            return !Exchange.transientFailure(error) || now-confirmed>=GRACE;
        }
        synchronized long verificationTime(long now,long startupRemaining) {
            long leaseRemaining = TimeUnit.NANOSECONDS.toMillis(GRACE - (now-confirmed));
            return Math.max(0L,Math.min(leaseRemaining,HEARTBEAT_MS + startupRemaining));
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

    static SourceSpec resolve(LaunchLink link,byte[] proof,File cache,RemoteRequest request,StartReceipt receipt)
            throws GeneralSecurityException, IOException {
        if (link.action != LaunchLink.PLAY || proof.length != 32) throw new SecurityException();
        Response response = request.fetch(receipt::remaining,failures -> metadata(link,proof,request,failures,receipt.now()));
        receipt.admit(response.sentAt(),response.budget());
        return new SourceSpec(link,response.info(),response.certificate(),cache);
    }

    private record Response(Metadata info, byte[] certificate,long sentAt,long budget) {}

    private static Response metadata(LaunchLink link,byte[] proof,RemoteRequest request,int failures,long sentAt)
            throws GeneralSecurityException,IOException {
        try (Exchange channel = new Exchange(link)) {
            request.attach(channel);
            channel.metadata(proof.length,failures);
            channel.send(proof);
            Exchange.Reply reply = channel.reply(200);
            Metadata info = decode(reply.data(), link.session);
            return new Response(info,channel.certificate(),sentAt,reply.startupMillis());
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

    void started(RemoteRequest request,StartReceipt receipt) throws IOException, GeneralSecurityException {
        request.bounded(receipt::remaining,() -> {
            Exchange.Reply result = signal(launch,resource + "/started",request,receipt);
            if (!result.opened()) throw new ProtocolException();
            return result;
        });
        lease.confirm(System.nanoTime());
    }

    void checkSender(RemoteRequest request,StartReceipt receipt) throws IOException, GeneralSecurityException {
        request.fetch(() -> lease.verificationTime(System.nanoTime(),receipt.remaining()),attempt -> {
            Exchange.Reply result = signal(launch,resource + "/heartbeat",request,null);
            if (!result.opened()) throw new IOException("playback pending");
            return result;
        });
        lease.confirm(System.nanoTime());
    }

    void heartbeat(RemoteRequest request,StartReceipt receipt) throws IOException, GeneralSecurityException {
        try {
            receipt.heartbeat(() -> signal(launch,resource + "/heartbeat",request,null).opened());
            lease.confirm(System.nanoTime());
        } catch (IOException error) {
            if (lease.expired(error,System.nanoTime())) throw error;
        }
    }

    private static Exchange.Reply signal(LaunchLink launch,String path,RemoteRequest reply,@Nullable StartReceipt receipt)
            throws IOException, GeneralSecurityException {
        try (Exchange channel = new Exchange(launch)) {
            reply.attach(channel);
            channel.post(path,0);
            if (receipt != null) receipt.submitted();
            return channel.reply(204);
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
            signal(sender,path,reply,null);
        } catch (GeneralSecurityException error) {
            throw new IOException(error);
        }
    }

    @Override public void close() throws IOException {
        Files.deleteIfExists(new File(ca).toPath());
    }
}
