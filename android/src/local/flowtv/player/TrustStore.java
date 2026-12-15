package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Base64;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class TrustStore {
    interface Record {
        String load();
        boolean save(String value);
    }

    private final Record record;
    private @Nullable LaunchLink pending;
    private @Nullable String challenge;
    private @Nullable String receiver;
    private String committed;

    TrustStore(Record record) {
        this.record = record;
        committed = record.load();
    }

    synchronized void begin(LaunchLink request, byte[] value) {
        if (request.action != LaunchLink.ENROLL || value.length != 32 || pending != null) {
            throw new SecurityException();
        }
        try {
            challenge = LaunchLink.encode(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (GeneralSecurityException error) {
            throw new SecurityException();
        }
        receiver = LaunchLink.encode(value);
        pending = request;
    }

    synchronized void cancel(LaunchLink request) {
        if (pending == request) {
            pending = null;
            challenge = null;
            receiver = null;
        }
    }

    private static boolean matches(LaunchLink pending, String challenge, LaunchLink reply, long now) {
        return pending.expires > now && challenge.equals(reply.challenge)
                && pending.origin().equals(reply.origin()) && pending.session.equals(reply.session)
                && pending.sender.equals(reply.sender) && pending.recipient.equals(reply.recipient)
                && pending.certificate.equals(reply.certificate) && !pending.nonce.equals(reply.nonce);
    }

    synchronized void accept(LaunchLink link, long now, boolean remoteEntry) {
        if (pending != null && pending.expires <= now) cancel(pending);
        String saved = committed;
        String binding = link.sender + "." + link.recipient;
        String[] parts = saved.split(";", -1);
        boolean known = parts[0].startsWith(binding + ".");
        if (link.action == LaunchLink.ENROLL) {
            if (!remoteEntry || pending != null || (!parts[0].isEmpty() && !known)) throw new SecurityException();
            remember(saved, parts[0], link, now);
            return;
        }
        if (link.action == LaunchLink.CONFIRM) {
            LaunchLink request = pending;
            if (!remoteEntry || request == null || challenge == null || receiver == null
                    || !matches(request, challenge, link, now)
                    || (!parts[0].isEmpty() && !known)) throw new SecurityException();
            remember(saved, binding + "." + receiver, link, now);
            cancel(request);
            return;
        }
        if (link.action != LaunchLink.PLAY || !known) throw new SecurityException();
        remember(saved, parts[0], link, now);
    }

    synchronized byte[] proof(LaunchLink link) {
        String binding = link.sender + "." + link.recipient + ".";
        if (link.action != LaunchLink.PLAY || !committed.startsWith(binding)) throw new SecurityException();
        String key = committed.substring(binding.length()).split(";",2)[0];
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getUrlDecoder().decode(key),"HmacSHA256"));
            return mac.doFinal(Base64.getUrlDecoder().decode(link.session));
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            throw new SecurityException();
        }
    }

    private void remember(String saved, String binding, LaunchLink link, long now) {
        String[] entries = saved.split(";", -1);
        Map<String,Long> used = new HashMap<>();
        for (int i = 1; i < entries.length; i++) {
            String[] pair = entries[i].split(",", -1);
            if (pair.length != 2) throw new SecurityException();
            long expiry = Long.parseLong(pair[1]);
            if (expiry > now) used.put(pair[0], expiry);
        }
        if (used.size() >= 128 || used.put(link.nonce, link.expires) != null) throw new SecurityException();
        StringBuilder next = new StringBuilder(binding);
        used.forEach((key, expiry) -> next.append(';').append(key).append(',').append(expiry));
        if (!record.save(next.toString())) throw new SecurityException();
        committed = next.toString();
    }
}
