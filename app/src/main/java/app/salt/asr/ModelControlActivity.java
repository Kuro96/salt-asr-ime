package app.salt.asr;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/** Explicit commands, independent of the active input method and editor. */
public final class ModelControlActivity extends Activity {
    private static final String STATUS = "app.salt.asr.action.STATUS";
    private static Toast feedback;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String action = getIntent().getAction();
        if (STATUS.equals(action)) {
            show(Transcriber.status(this));
        } else if (ModelControlService.PREWARM.equals(action) || ModelControlService.RELEASE.equals(action)) {
            // Once this activity finishes, Android can suppress background toasts.
            String message = Transcriber.commandStatus(this, ModelControlService.PREWARM.equals(action));
            if (ModelControlService.request(this, action, false)) show(message);
        }
        finish();
    }

    private void show(String message) {
        if (feedback != null) feedback.cancel();
        feedback = Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT);
        feedback.show();
    }
}
