package local.flowtv.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class LocalEntry extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent incoming = getIntent();
        if (state == null && Entry.local(incoming.getAction(), incoming.getScheme())) {
            Intent local = new Intent(this, Player.class);
            local.setAction(incoming.getAction());
            if (incoming.getData() != null) {
                local.setData(incoming.getData());
                local.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            startActivity(local);
        }
        finish();
    }
}
