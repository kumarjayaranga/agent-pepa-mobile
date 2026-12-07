package app.agentpepa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;

/**
 * Small jobs Pepa's bot asks of the app through `rish -c "am broadcast -n app.agentpepa/.CmdReceiver -a ..."`.
 * Protected by the DUMP permission: only the shell user (rish / adb) can send these, never another app.
 *   TYPE  --es b64 <base64 utf-8>   put text on the clipboard (Sinhala, emoji: `input text` can't), then she pastes
 *   ASIDE                            the voice panel steps aside (so she can see the screen under it); it comes back with her answer
 *   CHAT  --ez on true|false --es with <name>   "chatting for the owner" mode: screen stays on, ongoing notice with Stop
 *   ASK   --es title <t> --es text <q>          she needs the owner's word on something in that chat
 *   MAIL  --ei hours <n>             she reads his new emails (Gmail notifications) and handles them; 0 = off
 *   EYES                             result data = "<secret>|on" or "|off": the fast-eyes service (Eyes.java)
 *   GLOW  --ez on true|false         the working edge glow on/off
 *   MAILOPEN --es key <k>            open that email in Gmail (from its own notification) so she can reply on screen
 */
public class CmdReceiver extends BroadcastReceiver {
    static final String TAG = "PepaVoice";
    static final String CH_CHAT = "pepa_chat";
    static final int NID_CHAT = 44, NID_ASK = 45;
    static PowerManager.WakeLock screen;
    static volatile boolean chatting = false;   // she's chatting for the owner: the voice panel steps out of the way fast

    @Override
    public void onReceive(Context c, Intent i) {
        String a = String.valueOf(i.getAction());
        try {
            switch (a) {
                case "app.agentpepa.TYPE": {
                    String text = new String(Base64.decode(String.valueOf(i.getStringExtra("b64")), Base64.DEFAULT), StandardCharsets.UTF_8);
                    ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("pepa", text));
                    setResultCode(1);
                    break;
                }
                case "app.agentpepa.ASIDE":
                    setResultCode(VoiceActivity.stepAside() ? 1 : 0);
                    break;
                case "app.agentpepa.CHAT":
                    chat(c, i.getBooleanExtra("on", false), i.getStringExtra("with"));
                    setResultCode(1);
                    break;
                case "app.agentpepa.WATCH":
                    WaWatch.watch(c, String.valueOf(i.getStringExtra("title")).trim(), Math.max(1, i.getIntExtra("hours", 6)));
                    setResultCode(WaWatch.me != null ? 1 : 2);   // 2: saved, but notification access is off
                    break;
                case "app.agentpepa.UNWATCH":
                    WaWatch.unwatch(c, i.getStringExtra("title"));
                    setResultCode(1);
                    break;
                case "app.agentpepa.MAIL":
                    WaWatch.mail(c, Math.max(0, i.getIntExtra("hours", 24)));
                    setResultCode(WaWatch.me != null ? 1 : 2);
                    break;
                case "app.agentpepa.MAILOPEN":
                    setResultCode(WaWatch.openMail(String.valueOf(i.getStringExtra("key"))) ? 1 : 0);
                    break;
                case "app.agentpepa.EYES":   // the fast-eyes secret and whether the owner has turned the service on (shell only)
                    setResultData(Eyes.token(c) + "|" + (Eyes.me != null ? "on" : "off"));
                    setResultCode(1);
                    break;
                case "app.agentpepa.GLOW":   // --ez on true|false: the working edge glow on/off
                    Glow.setEnabled(c, i.getBooleanExtra("on", true));
                    setResultCode(1);
                    break;
                case "app.agentpepa.ASK":
                    ask(c, i.getStringExtra("title"), i.getStringExtra("text"));
                    setResultCode(1);
                    break;
            }
        } catch (Exception e) {
            Log.w(TAG, "cmd " + a + ": " + e);
            setResultCode(0);
        }
    }

    static NotificationManager nm(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH_CHAT) == null)
            nm.createNotificationChannel(new NotificationChannel(CH_CHAT, "Pepa chatting for you", NotificationManager.IMPORTANCE_HIGH));
        return nm;
    }

    @SuppressWarnings("deprecation")
    static void chat(Context c, boolean on, String with) {
        chatting = on;
        if (screen != null && screen.isHeld()) screen.release();
        if (!on) { nm(c).cancel(NID_CHAT); return; }
        // the chat must stay on screen for her to read it: keep the screen on (dim) while she chats, at most 3 hours
        screen = ((PowerManager) c.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "pepa:chat");
        screen.acquire(3 * 3600_000L);
        PendingIntent stop = PendingIntent.getBroadcast(c, 7, new Intent(c, Stop.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm(c).notify(NID_CHAT, new Notification.Builder(c, CH_CHAT).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Pepa is chatting with " + with + " as you")
                .setContentText("Keep the chat open. Type yourself or tap Stop to take over.")
                .setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build());
    }

    /** The ongoing "Pepa is answering … for you" notice, with Stop. */
    static void watching(Context c, java.util.List<String> who) {
        if (who.isEmpty()) { nm(c).cancel(NID_CHAT); return; }
        PendingIntent stop = PendingIntent.getBroadcast(c, 7, new Intent(c, Stop.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH_CHAT).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Pepa is answering " + String.join(", ", who) + " for you")
                .setContentText(WaWatch.me == null ? "Turn on notification access for Agent Pepa so she can see their messages."
                        : "She replies as you. Open the chat to take over, or tap Stop.")
                .setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        nm(c).notify(NID_CHAT, b.build());
    }

    static void ask(Context c, String title, String text) {
        PendingIntent talk = PendingIntent.getActivity(c, 8, new Intent(c, VoiceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm(c).notify(NID_ASK, new Notification.Builder(c, CH_CHAT).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Pepa · " + title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text + "\nSay \"Hey Pepa\" and tell me."))
                .setContentIntent(talk).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_MESSAGE).build());
    }

    /** The Stop button on the "chatting as you" notice (not exported: only that notice can send it). */
    public static class Stop extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            final PendingResult r = goAsync();
            new Thread(() -> {
                try {
                    WaWatch.unwatch(c, null);
                    Bot.postJson("/api/chat/stop", "{\"why\":\"the owner tapped Stop\"}");
                } finally { chat(c, false, null); nm(c).cancel(NID_CHAT); r.finish(); }
            }).start();
        }
    }
}
