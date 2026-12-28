package local.mitv.root;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private TextView status;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setGravity(Gravity.CENTER);
        ll.setPadding(48, 48, 48, 48);
        TextView title = new TextView(this);
        title.setText("MiTV Root");
        title.setTextSize(32);
        status = new TextView(this);
        status.setTextSize(20);
        status.setPadding(0, 24, 0, 24);
        Button btn = new Button(this);
        btn.setText("Jetzt einrichten");
        btn.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                SetupService.start(MainActivity.this, "manual", true);
            }
        });
        ll.addView(title);
        ll.addView(status);
        ll.addView(btn);
        setContentView(ll);
        if (getIntent() != null && getIntent().getBooleanExtra("run", false)) {
            SetupService.start(this, "activity-run", getIntent().getBooleanExtra("force", false));
        }
        refresh();
        h.postDelayed(new Runnable() {
            @Override public void run() {
                refresh();
                h.postDelayed(this, 1500);
            }
        }, 1500);
    }

    private void refresh() {
        status.setText(Setup.statusText(this));
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
