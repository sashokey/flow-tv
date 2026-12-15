package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;

public final class LaunchLinkTest {
    static final long NOW = 1800000000000L;
    static final Properties fixture = new Properties();
    static String get(String key) {
        String value = fixture.getProperty(key);
        if (value == null) throw new AssertionError(key);
        return value;
    }
    static void reject(Runnable op) {
        try {
            op.run();
            throw new AssertionError("accepted invalid link");
        } catch (SecurityException expected) {}
    }
    static void require(boolean value) {
        if (!value) throw new AssertionError();
    }
    static final class Memory implements TrustStore.Record {
        String data = "";
        boolean writable = true;
        @Nullable String transientValue;
        public String load() { return transientValue == null ? data : transientValue; }
        public boolean save(String value) { if (!writable) { transientValue = value; return false; } transientValue = null; data = value; return true; }
    }

    static void testExpiredPairing(byte[] challenge) {
        Memory record = new Memory();
        TrustStore store = new TrustStore(record);
        LaunchLink request = LaunchLink.parse(get("enroll"), NOW, store, true);
        store.begin(request, challenge);
        LaunchLink later = LaunchLink.parse(get("later"), NOW + 31000, store, true);
        store.begin(later, challenge);
        reject(() -> LaunchLink.parse(get("confirm"), NOW + 31000, store, true));
    }

    static void testCancellation(byte[] challenge) {
        Memory record = new Memory();
        TrustStore store = new TrustStore(record);
        LaunchLink request = LaunchLink.parse(get("enroll"), NOW, store, true);
        store.begin(request, challenge);
        store.cancel(request);
        reject(() -> LaunchLink.parse(get("enroll"), NOW, new TrustStore(record), true));
        LaunchLink retry = LaunchLink.parse(get("retry"), NOW, store, true);
        store.begin(retry, challenge);
        store.cancel(request);
        reject(() -> LaunchLink.parse(get("confirm"), NOW, store, true));
        reject(() -> LaunchLink.parse(get("another"), NOW, store, true));
    }

    public static void main(String[] args) throws Exception {
        try (InputStream input = Files.newInputStream(Path.of(args[0]))) {
            fixture.load(input);
        }
        Memory record = new Memory();
        TrustStore store = new TrustStore(record);
        String url = get("play");
        reject(() -> LaunchLink.parse(url, NOW, store));
        reject(() -> LaunchLink.parse(get("confirm"), NOW, store));
        reject(() -> LaunchLink.parse(get("enroll"), NOW, store, false));
        LaunchLink request = LaunchLink.parse(get("enroll"), NOW, store, true);
        byte[] challenge = new byte[32];
        for (int i=0;i<32;i++) challenge[i]=(byte)(i+1);
        testExpiredPairing(challenge);
        testCancellation(challenge);
        store.begin(request, challenge);
        reject(() -> LaunchLink.parse(get("wrong"), NOW, store));
        reject(() -> LaunchLink.parse(url, NOW, new TrustStore(record)));
        record.writable = false;
        reject(() -> LaunchLink.parse(get("confirm"), NOW, store, true));
        record.writable = true;
        reject(() -> LaunchLink.parse(url, NOW, store));
        record.transientValue = null;
        reject(() -> LaunchLink.parse(url, NOW, new TrustStore(record)));
        record.writable = true;
        LaunchLink result = LaunchLink.parse(get("confirm"), NOW, store, true);
        require(LaunchLink.encode(result.receipt()).equals(get("ack")));
        require(!record.data.isEmpty());
        TrustStore rebooted = new TrustStore(record);
        reject(() -> LaunchLink.parse(get("enroll"), NOW, rebooted, true));
        for (@Nullable String invalid : new @Nullable String[]{get("expired"),get("foreign"),get("forged"),get("enroll"),
                url+"#tag",url+"&d=x",url.replace("v1","v2"),url.replace("play","other"),
                url.replace("?d=","?d=A"),url+"=",url+".".repeat(2048),null}) {
            reject(() -> LaunchLink.parse(invalid, NOW, rebooted));
        }
        reject(() -> LaunchLink.parse(url, NOW - 90000, rebooted));
        LaunchLink launch = LaunchLink.parse(url, NOW, rebooted);
        require(LaunchLink.encode(rebooted.proof(launch)).equals(get("expected_proof")));
        require(launch.origin().equals("https://192.168.10.8:34567"));
        reject(() -> LaunchLink.parse(url, NOW, new TrustStore(record)));
        reject(() -> LaunchLink.parse(get("confirm"), NOW, rebooted, true));
        System.out.println("LaunchLinkTest passed");
    }
}
