package local.flowtv.player;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

final class DurableTrust implements TrustStore.Record {
    private final File path;

    DurableTrust(File file) { path = file; }

    @Override public String load() {
        try {
            if (Files.notExists(path.toPath())) return "";
            if (path.length() <= 0 || path.length() > 32768) throw new SecurityException();
            return new String(Files.readAllBytes(path.toPath()),StandardCharsets.US_ASCII);
        } catch (IOException failure) {
            throw new SecurityException();
        }
    }

    @Override public boolean save(String value) {
        File next = new File(path.getParentFile(),path.getName() + ".next");
        try {
            try (FileOutputStream stream = new FileOutputStream(next)) {
                stream.write(value.getBytes(StandardCharsets.US_ASCII));
                stream.getFD().sync();
            }
            Files.move(next.toPath(),path.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException failure) {
            next.delete();
            return false;
        }
    }
}
