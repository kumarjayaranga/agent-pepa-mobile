package app.agentpepa;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pepa answers for the owner from the notifications his apps post:
 *  - chats he named ("chat with him") in WhatsApp, WhatsApp Business and SMS: the notification carries the new
 *    messages and a Reply button, so the chat needn't be open, the screen can be off and the phone locked;
 *  - his email, once he says "handle my emails": each new Gmail notification goes to her bot, which decides
 *    (ignore / tell the owner / reply). Only mail that arrives AFTER he turned it on, never the old ones in the shade.
 * Everything else is ignored here: never logged, never forwarded. Codes (OTP, verification) never leave the phone.
 */
public class WaWatch extends NotificationListenerService {
    static final String TAG = "PepaVoice";
    static final String PREFS = "wawatch";
    static final long HOURS = 3600_000L;
    static final String GMAIL = "com.google.android.gm";
    static final Set<String> CHAT_APPS = new HashSet<>(Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging"));
    /** One-time codes, verification and login codes: those are never handed to anyone, Pepa included. */
    static final Pattern CODE = Pattern.compile(
            "(?i)(otp|one[- ]?time|verif|passcode|pass code|security code|login code|sign[- ]?in code|\\bpin\\b|\\bcode\\b|කේතය|මුරපද)");
    static final Pattern DIGITS = Pattern.compile("\\d{4,8}");
    static volatile WaWatch me;
    static final Map<String, Notification.Action> replyTo = new HashMap<>();   // chat id -> its Reply button
    static final Map<String, ArrayList<String>> ours = new HashMap<>();        // what she sent there (to tell his own replies apart)
    static final Map<String, Notification> mails = new HashMap<>();            // mail notification key -> the notification
    static final Set<String> mailSeen = new HashSet<>();
    Thread outbox;

    static boolean isCode(String text) {
        return text != null && CODE.matcher(text).find() && DIGITS.matcher(text).find();
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, MODE_PRIVATE); }

    /** {"watch": {id: {title, until, last, pkg}}, "bind": {title: until}, "mail": {until, since}} */
    static JSONObject load(Context c) {
        try { return new JSONObject(prefs(c).getString("state", "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    static void save(Context c, JSONObject s) { prefs(c).edit().putString("state", s.toString()).apply(); }

    static JSONObject sub(JSONObject o, String k) {
        JSONObject r = o.optJSONObject(k);
        if (r == null) { r = new JSONObject(); try { o.put(k, r); } catch (Exception ignored) { } }
        return r;
    }

    /** "+94 71 234 5678", "071 234 5678" and "0712345678" are the same person; names compare without case. */
    static boolean sameName(String a, String b) {
        a = clean(a); b = clean(b);
        if (a.equalsIgnoreCase(b)) return true;
        if (a.matches("[\\d\\s+\\-()]+") && b.matches("[\\d\\s+\\-()]+")) {
            String da = a.replaceAll("\\D", ""), db = b.replaceAll("\\D", "");
            return da.length() >= 9 && db.length() >= 9 && da.substring(da.length() - 9).equals(db.substring(db.length() - 9));
        }
        return false;
    }

    static String clean(String s) {   // WhatsApp and Messages wrap numbers in invisible direction marks
        return s == null ? "" : s.replaceAll("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]", "").trim();
    }

    /** From her bot (CmdReceiver): watch the chat with this exact title; the id is learned from its next notification. */
    static synchronized void watch(Context c, String title, long hours) {
        JSONObject s = load(c);
        try {
            long until = System.currentTimeMillis() + hours * HOURS;
            sub(s, "bind").put(title, until);
            JSONObject w = sub(s, "watch");   // already known: just extend it
            for (java.util.Iterator<String> it = w.keys(); it.hasNext(); ) {
                JSONObject e = w.getJSONObject(it.next());
                if (sameName(title, e.optString("title"))) e.put("until", until);
            }
        } catch (Exception ignored) { }
        save(c, s);
        CmdReceiver.watching(c, titles(c));
        WaWatch w = me;
        if (w != null) { w.rescan(); w.startOutbox(); }
    }

    static synchronized void unwatch(Context c, String title) {
        JSONObject s = load(c);
        if (title == null || title.isEmpty()) { s = new JSONObject(); replyTo.clear(); mails.clear(); }
        else {
            sub(s, "bind").remove(title);
            JSONObject w = sub(s, "watch");
            ArrayList<String> drop = new ArrayList<>();
            for (java.util.Iterator<String> it = w.keys(); it.hasNext(); ) {
                String id = it.next();
                if (sameName(title, w.optJSONObject(id).optString("title"))) drop.add(id);
            }
            for (String id : drop) { w.remove(id); replyTo.remove(id); }
        }
        save(c, s);
        CmdReceiver.watching(c, titles(c));
    }

    /** "handle my emails": hours > 0 turns it on from now (old mail is left alone), 0 turns it off. */
    static synchronized void mail(Context c, int hours) {
        JSONObject s = load(c);
        try {
            if (hours <= 0) s.remove("mail");
            else {
                JSONObject m = sub(s, "mail");
                long now = System.currentTimeMillis();
                if (m.optLong("until") < now) m.put("since", now);   // newly on: start from now
                m.put("until", now + hours * HOURS);
            }
        } catch (Exception ignored) { }
        if (hours <= 0) mails.clear();
        save(c, s);
        CmdReceiver.watching(c, titles(c));
        WaWatch w = me;
        if (w != null) { w.rescan(); w.startOutbox(); }
    }

    static boolean mailOn(Context c) { return sub(load(c), "mail").optLong("until") > System.currentTimeMillis(); }

    static ArrayList<String> titles(Context c) {
        ArrayList<String> out = new ArrayList<>();
        JSONObject s = load(c);
        long now = System.currentTimeMillis();
        JSONObject w = sub(s, "watch"), b = sub(s, "bind");
        for (java.util.Iterator<String> it = w.keys(); it.hasNext(); ) {
            JSONObject e = w.optJSONObject(it.next());
            if (e != null && e.optLong("until") > now && !out.contains(e.optString("title"))) out.add(e.optString("title"));
        }
        for (java.util.Iterator<String> it = b.keys(); it.hasNext(); ) {
            String t = it.next();
            boolean dup = false;
            for (String o : out) if (sameName(o, t)) dup = true;
            if (b.optLong(t) > now && !dup) out.add(t);
        }
        if (sub(s, "mail").optLong("until") > now) out.add("your email");
        return out;
    }

    /** Open that email in Gmail, through Gmail's own notification (so she can reply on the screen). */
    static boolean openMail(String key) {
        Notification n;
        synchronized (mails) { n = mails.get(key); }
        if (n == null || n.contentIntent == null) return false;
        try {
            n.contentIntent.send();
            return true;
        } catch (PendingIntent.CanceledException e) {
            synchronized (mails) { mails.remove(key); }
            return false;
        }
    }

    @Override
    public void onListenerConnected() {
        me = this;
        rescan();
        startOutbox();
    }

    @Override
    public void onListenerDisconnected() { if (me == this) me = null; }

    void rescan() {
        try { for (StatusBarNotification sbn : getActiveNotifications()) onNotificationPosted(sbn); } catch (Exception ignored) { }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (GMAIL.equals(pkg)) { mail(sbn); return; }
        if (!CHAT_APPS.contains(pkg)) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle x = n.extras;
        if (x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return;   // never groups
        String sid = n.getShortcutId();
        if (sid == null || sid.isEmpty()) sid = sbn.getTag() != null ? sbn.getTag() : String.valueOf(sbn.getId());
        String id = "com.whatsapp".equals(pkg) ? sid : pkg + "|" + sid;   // WhatsApp ids stay as they were
        CharSequence ct = x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        CharSequence tt = x.getCharSequence(Notification.EXTRA_TITLE);
        String title = clean(String.valueOf(ct != null ? ct : tt != null ? tt : ""));
        handle(id, pkg, title, n, x, sbn.getPostTime());
    }

    synchronized void handle(String id, String pkg, String title, Notification n, Bundle x, long posted) {
        long now = System.currentTimeMillis();
        JSONObject s = load(this);
        JSONObject w = sub(s, "watch"), b = sub(s, "bind");
        JSONObject e = w.optJSONObject(id);
        try {
            if (e == null) {
                long until = 0;
                String named = null;
                for (java.util.Iterator<String> it = b.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (sameName(k, title) && b.optLong(k) > until) { until = b.optLong(k); named = k; }
                }
                if (until < now) return;   // not a chat he named: ignore completely
                for (java.util.Iterator<String> it = w.keys(); it.hasNext(); ) {   // two chats with the same name: ask him
                    JSONObject o = w.optJSONObject(it.next());
                    if (o != null && sameName(title, o.optString("title")) && o.optLong("until") > now
                            && pkg.equals(o.optString("pkg", "com.whatsapp"))) {
                        Bot.postJson("/api/watch/clash", "{\"title\":" + Bot.jsonStr(title) + "}");
                        return;
                    }
                }
                // the name he gave is the chat's name from now on (the notification's own title can change, e.g. "You")
                e = new JSONObject().put("title", named).put("until", until).put("pkg", pkg).put("last", now - 10 * 60_000L);
                w.put(id, e);
                save(this, s);
            }
            if (e.optLong("until") < now) return;
            title = e.optString("title", title);
            for (Notification.Action a : n.actions == null ? new Notification.Action[0] : n.actions) {
                RemoteInput[] ri = a.getRemoteInputs();
                if (ri != null && ri.length > 0) { replyTo.put(id, a); break; }
            }
            long last = e.optLong("last");
            JSONArray fresh = new JSONArray(), hist = new JSONArray();
            long newest = last;
            boolean hisOwn = false;
            // his own lines: no sender, or the sender is "him" (the notification's messaging user)
            String selfName = "";
            Object mu = x.get(Notification.EXTRA_MESSAGING_PERSON);
            if (mu instanceof android.app.Person && ((android.app.Person) mu).getName() != null) selfName = ((android.app.Person) mu).getName().toString();
            else if (x.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME) != null) selfName = x.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME).toString();
            Parcelable[] raw = x.getParcelableArray(Notification.EXTRA_MESSAGES);
            ArrayList<Bundle> msgs = new ArrayList<>();
            if (raw != null) for (Parcelable p : raw) msgs.add((Bundle) p);
            else {   // no message list (some SMS apps): the notification's own text is the one new message
                CharSequence tx = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
                if (tx == null) tx = x.getCharSequence(Notification.EXTRA_TEXT);
                if (tx == null) return;
                Bundle m = new Bundle();
                m.putCharSequence("text", tx);
                m.putLong("time", posted);
                m.putCharSequence("sender", title);
                msgs.add(m);
            }
            for (Bundle m : msgs) {
                String text = String.valueOf(m.getCharSequence("text", ""));
                long t = m.getLong("time");
                CharSequence snd = m.getCharSequence("sender");
                Object sp = m.get("sender_person");
                String spName = sp instanceof android.app.Person && ((android.app.Person) sp).getName() != null ? ((android.app.Person) sp).getName().toString() : null;
                String who = snd != null ? snd.toString() : spName;
                ArrayList<String> mine = ours.get(id);
                boolean sentByHer = mine != null && mine.contains(text.trim());
                boolean self = sentByHer || who == null || "You".equalsIgnoreCase(who.trim())
                        || (!selfName.isEmpty() && selfName.equals(who) && !sameName(selfName, title));
                boolean code = isCode(text);
                hist.put(new JSONObject().put("me", self).put("text", code ? "[a code: hidden]" : text).put("time", t));
                if (t <= last) continue;
                newest = Math.max(newest, t);
                if (sentByHer) { mine.remove(text.trim()); continue; }   // her own reply coming back: never an incoming
                if (self) hisOwn = true;   // he answered from the notification himself
                else if (code) fresh.put(new JSONObject().put("text", "[they sent a code or OTP: hidden from you]").put("time", t));
                else fresh.put(new JSONObject().put("text", text).put("time", t));
            }
            if (newest <= last) return;
            e.put("last", newest);
            save(this, s);
            final JSONObject body = new JSONObject().put("id", id).put("title", title).put("app", pkg).put("msgs", fresh)
                    .put("history", hist).put("his_own", hisOwn).put("can_reply", replyTo.containsKey(id));
            new Thread(() -> {
                if (Bot.ensureUp(this, null)) Bot.postJson("/api/watch/incoming", body.toString());
            }, "pepa-wa-in").start();
            startOutbox();
        } catch (Exception ex) {
            Log.w(TAG, "watch: " + ex.getClass().getSimpleName());
        }
    }

    /** A new email (Gmail's notification for one mail): hand it to her bot, which decides what to do. */
    void mail(StatusBarNotification sbn) {
        try {
            JSONObject m = sub(load(this), "mail");
            long now = System.currentTimeMillis();
            if (m.optLong("until") < now) return;
            if (sbn.getPostTime() < m.optLong("since")) return;   // already there before he turned it on: not hers
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            String ch = n.getChannelId();   // Gmail's mail channels are "^nc_1_mail_<account>"; skip sync errors, account notices
            if (ch != null && !ch.toLowerCase().contains("mail")) return;
            Bundle x = n.extras;
            String from = clean(String.valueOf(x.getCharSequence(Notification.EXTRA_TITLE, "")));
            String subject = String.valueOf(x.getCharSequence(Notification.EXTRA_TEXT, ""));
            String big = String.valueOf(x.getCharSequence(Notification.EXTRA_BIG_TEXT, subject));
            String account = String.valueOf(x.getCharSequence(Notification.EXTRA_SUB_TEXT, ""));
            if (from.isEmpty() || subject.isEmpty()) return;
            String key = sbn.getKey();
            synchronized (mails) {
                if (!mailSeen.add(key + "|" + from + "|" + subject)) return;   // same mail re-posted (read on another device...)
                mails.put(key, n);
            }
            boolean code = isCode(subject + " " + big);
            boolean inline = false;
            for (Notification.Action a : n.actions == null ? new Notification.Action[0] : n.actions)
                if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) { inline = true; replyTo.put("mail|" + key, a); }
            final JSONObject body = new JSONObject().put("key", key).put("from", from).put("account", account)
                    .put("subject", code ? "[a login / verification code mail]" : subject)
                    .put("text", code ? "" : big).put("time", sbn.getPostTime()).put("code", code).put("inline", inline);
            new Thread(() -> {
                if (Bot.ensureUp(this, null)) Bot.postJson("/api/mail/incoming", body.toString());
            }, "pepa-mail-in").start();
        } catch (Exception ex) {
            Log.w(TAG, "mail: " + ex.getClass().getSimpleName());
        }
    }

    /** What she wants to say goes out through the chat's own Reply button. */
    void startOutbox() {
        if (outbox != null && outbox.isAlive()) return;
        outbox = new Thread(() -> {
            while (me == this && !titles(this).isEmpty()) {
                String body = Bot.get("/api/watch/outbox", 5000);
                try {
                    JSONArray items = body == null ? new JSONArray() : new JSONObject(body).optJSONArray("items");
                    for (int k = 0; items != null && k < items.length(); k++) {
                        JSONObject it = items.getJSONObject(k);
                        String id = it.optString("id"), text = it.optString("text");
                        long wait = it.optLong("delay_ms", 0);
                        if (wait > 0) Thread.sleep(Math.min(wait, 15000));
                        boolean ok = send(id, text);
                        Bot.postJson("/api/watch/sent", new JSONObject().put("id", id).put("title", it.optString("title"))
                                .put("text", text).put("ok", ok).toString());
                    }
                } catch (Exception ignored) { }
                try { Thread.sleep(2000); } catch (InterruptedException ie) { return; }
            }
        }, "pepa-wa-out");
        outbox.start();
    }

    boolean send(String id, String text) {
        Notification.Action a = replyTo.get(id);
        if (id.startsWith("mail|")) { if (!mailOn(this)) return false; }   // an email reply from Gmail's own Reply box
        else {
            JSONObject e = sub(load(this), "watch").optJSONObject(id);
            if (e == null || e.optLong("until") < System.currentTimeMillis()) return false;
        }
        if (a == null || text.isEmpty()) return false;
        try {
            RemoteInput[] ri = a.getRemoteInputs();
            Intent fill = new Intent();
            Bundle res = new Bundle();
            for (RemoteInput r : ri) res.putCharSequence(r.getResultKey(), text);
            RemoteInput.addResultsToIntent(ri, fill, res);
            synchronized (ours) {
                ArrayList<String> mine = ours.get(id);
                if (mine == null) ours.put(id, mine = new ArrayList<>());
                mine.add(text.trim());
            }
            a.actionIntent.send(this, 0, fill);
            return true;
        } catch (PendingIntent.CanceledException ex) {
            replyTo.remove(id);   // that notification is gone (he opened the chat): wait for the next one
            return false;
        }
    }
}
