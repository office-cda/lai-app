package io.github.officecda.lai;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Entry point for the headset's long-press "voice command"; it can only start talking. */
public class VoiceCommandActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        startActivity(new Intent(this, ActionActivity.class).setAction(VoiceService.TALK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}
