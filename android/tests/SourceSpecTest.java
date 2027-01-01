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
        SourceSpec.Lease lease=new SourceSpec.Lease(0);
        if (lease.verificationTime(45000000000L,0) != 15000 ||
                lease.verificationTime(60000000000L,0) != 0)
            throw new AssertionError("exceeded confirmed lease");
        SourceSpec.Lease renewed=new SourceSpec.Lease(40000000000L);
        if (renewed.verificationTime(45000000000L,0) != 20000 ||
                renewed.verificationTime(50000000000L,-5000) != 15000 ||
                renewed.verificationTime(65000000000L,-20000) != 0)
            throw new AssertionError("unbounded sender check");
        java.io.IOException lost=new java.io.EOFException();
        if (lease.expired(lost,20000000000L) || lease.expired(lost,40000000000L) ||
                !lease.expired(lost,60000000000L)) throw new AssertionError("heartbeat grace");
        lease.confirm(50000000000L);
        if (lease.expired(lost,70000000000L) ||
                !lease.expired(new java.net.ProtocolException(),70000000000L))
            throw new AssertionError("heartbeat reset or denial");
        SourceSpec.Lease paused = new SourceSpec.Lease(0);
        paused.pause(true,0);
        if (paused.expired(lost,180000000000L) || paused.expired(new java.net.SocketTimeoutException(),600000000000L))
            throw new AssertionError("pause ended during outage");
        if (!paused.expired(new java.net.ProtocolException(),1000000000L) ||
                !paused.expired(new javax.net.ssl.SSLPeerUnverifiedException("peer"),1000000000L))
            throw new AssertionError("pause ignored a rejected request");
        if (!paused.pause(false,601000000000L)) throw new AssertionError("reused a disconnected stream");
        if (paused.expired(lost,601000000000L)) throw new AssertionError("resume lost recovery window");
        paused.confirm(602000000000L);
        if (!paused.expired(lost,665000000000L)) throw new AssertionError("normal limit not restored");
        paused.pause(true,602000000000L);
        if (!paused.expired(lost,1600000000000L)) throw new AssertionError("abandoned session");
        SourceSpec.Lease healthy = new SourceSpec.Lease(0);
        healthy.pause(true,0);
        if (healthy.pause(false,1000000000L)) throw new AssertionError("restarted a healthy short pause");
        healthy.pause(true,2000000000L);
        healthy.confirm(25000000000L);
        if (!healthy.pause(false,27000000000L)) throw new AssertionError("stale media connection reused");
        if (healthy.recoveryMillis(205000000000L) < 600000 || healthy.recoveryMillis(900000000000L) != 0)
            throw new AssertionError("reconnect deadline");
        healthy.pause(true,28000000000L);
        if (healthy.expired(lost,29000000000L)) throw new AssertionError("brief outage");
        healthy.confirm(30000000000L);
        if (!healthy.pause(false,31000000000L)) throw new AssertionError("missed broken range after heartbeat");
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
