package local.bravia.root;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String action = i == null ? "null" : i.getAction();
        Log.i("BraviaRoot", "boot broadcast: " + action);
        SetupService.start(c, action, false);
    }
}
