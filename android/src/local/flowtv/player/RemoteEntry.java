package local.flowtv.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class RemoteEntry extends Activity {
    @Override protected void onCreate(Bundle state) {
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
