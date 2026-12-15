package local.flowtv.player;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

final class Enrollment {
    final LaunchLink request;
    private final byte[] challenge = new byte[32];
    private final ArrayBlockingQueue<byte[]> receipt = new ArrayBlockingQueue<>(1);

    Enrollment(LaunchLink link, TrustStore trust) {
        request = link;
        new SecureRandom().nextBytes(challenge);
        trust.begin(link, challenge);
    }

    void confirm(LaunchLink verified) throws GeneralSecurityException {
        if (!request.session.equals(verified.session) || !receipt.offer(verified.receipt())) {
            throw new SecurityException();
        }
    }

    void run() throws IOException, GeneralSecurityException, InterruptedException {
        try (Exchange channel = new Exchange(request)) {
            channel.open("POST", "enroll", 64);
            channel.send(challenge);
            long remaining = request.expires - System.currentTimeMillis();
            byte[] data = receipt.poll(Math.max(0, remaining), TimeUnit.MILLISECONDS);
            if (data == null) throw new IOException();
            channel.send(data);
            channel.receive(204);
        }
    }
}
