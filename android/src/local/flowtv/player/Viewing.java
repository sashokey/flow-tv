package local.flowtv.player;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

final class Viewing {
    private Viewing() {}
    record Option(long target,boolean selected,String label) {}

    static String key(long length,String identity) throws NoSuchAlgorithmException {
        byte[] source = (length + "/" + identity).getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(source));
    }

    static long resume(long saved,long start,long end) {
        return end>0 && saved>=end ? start : Math.max(saved,start);
    }

    static int channels(int[] counts) {
        int maximum = 2;
        for (int count : counts) {
            if (count==8) return 8;
            if (count==6) maximum=6;
        }
        return maximum;
    }

    static List<Option> options(byte[] data) {
        ArrayList<Option> result = new ArrayList<>();
        for (String row : new String(data,StandardCharsets.UTF_8).split("\n")) {
            if (row.isEmpty()) continue;
            String[] fields = row.split("\t",3);
            result.add(new Option(Long.parseLong(fields[0]),"1".equals(fields[1]),fields[2]));
        }
        return result;
    }
}
