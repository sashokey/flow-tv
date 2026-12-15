package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

final class LaunchLink {
    static final int PLAY = 1;
    static final int ENROLL = 2;
    static final int CONFIRM = 3;
    private static final String PREFIX = "flowtv://play/v1?d=";
    private static final int PACKET_LENGTH = 234;
    final int action;
    final long expires;
    final String nonce;
    final String session;
    final String recipient;
    final String sender;
    final String certificate;
    final String challenge;
    private final String origin;
    private final String canonical;

    byte[] receipt() throws GeneralSecurityException {
        if (action != CONFIRM) throw new SecurityException();
        return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.US_ASCII));
    }

    private LaunchLink(ByteBuffer data, String sender, long now, String canonical) throws java.net.UnknownHostException {
        this.sender = sender;
        this.canonical = canonical;
        action = data.get();
        InetAddress address = InetAddress.getByAddress(read(data, 4));
        int port = Short.toUnsignedInt(data.getShort());
        expires = data.getLong();
        if (!address.isSiteLocalAddress() || port < 1024 || expires <= now || expires > now + 60000) {
            throw new SecurityException();
        }
        origin = "https://" + address.getHostAddress() + ":" + port;
        nonce = identifier(data, 16);
        session = identifier(data, 16);
        certificate = identifier(data, 32);
        recipient = identifier(data, 32);
        byte[] proof = read(data, 32);
        if ((action == CONFIRM) == Arrays.equals(proof, new byte[32])) throw new SecurityException();
        challenge = encode(proof);
    }

    String origin() { return origin; }
    String base() { return origin + "/s/" + session + "/"; }

    private static byte[] read(ByteBuffer buffer, int count) {
        byte[] result = new byte[count];
        buffer.get(result);
        return result;
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String identifier(ByteBuffer data, int length) {
        byte[] bytes = read(data, length);
        if (Arrays.equals(bytes, new byte[length])) throw new SecurityException();
        return encode(bytes);
    }

    private static byte[] decode(String field) {
        byte[] data = Base64.getUrlDecoder().decode(field);
        if (!encode(data).equals(field)) throw new SecurityException();
        return data;
    }

    static LaunchLink inspect(@Nullable String uri, long now) {
        try {
            return verify(uri, now);
        } catch (GeneralSecurityException | java.net.UnknownHostException | IllegalArgumentException error) {
            throw new SecurityException();
        }
    }

    private static LaunchLink verify(@Nullable String link, long now)
            throws GeneralSecurityException, java.net.UnknownHostException {
        if (link == null || link.length() > 800 || !link.startsWith(PREFIX)) throw new SecurityException();
        int separator = link.indexOf('.', PREFIX.length());
        if (separator <= PREFIX.length()) throw new SecurityException();
        byte[] body = decode(link.substring(PREFIX.length(), separator));
        if (body.length != PACKET_LENGTH) throw new SecurityException();
        byte[] spki = Arrays.copyOfRange(body, body.length - 91, body.length);
        PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
        if (!Arrays.equals(spki, key.getEncoded())) throw new SecurityException();
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(link.substring(0, separator).getBytes(StandardCharsets.US_ASCII));
        if (!verifier.verify(decode(link.substring(separator + 1)))) throw new SecurityException();
        String id = encode(MessageDigest.getInstance("SHA-256").digest(spki));
        return new LaunchLink(ByteBuffer.wrap(body), id, now, link);
    }

    static LaunchLink parse(@Nullable String uri, long now, TrustStore trust) {
        return parse(uri, now, trust, false);
    }

    static LaunchLink parse(@Nullable String uri, long now, TrustStore trust, boolean remoteEntry) {
        try {
            LaunchLink result = verify(uri, now);
            trust.accept(result, now, remoteEntry);
            return result;
        } catch (GeneralSecurityException | java.net.UnknownHostException | IllegalArgumentException e) {
            throw new SecurityException();
        }
    }
}
