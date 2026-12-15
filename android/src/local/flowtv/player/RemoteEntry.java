package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class RemoteEntry extends Activity {
    @Override protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        Intent incoming = getIntent();
        if (state == null && Entry.remote(incoming.getAction(), incoming.getScheme())) {
            Intent verified = new Intent(this, Player.class);
            verified.setAction(Player.REMOTE);
            verified.setData(incoming.getData());
            startActivity(verified);
        }
        finish();
    }
}
