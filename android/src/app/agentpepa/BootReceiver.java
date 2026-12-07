package app.agentpepa;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a restart Android won't let the microphone start by itself, so remind him with one tap to turn it back on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent in) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(in.getAction())) VoiceService.remindOff(c);
    }
}
