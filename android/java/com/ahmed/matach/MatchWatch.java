package com.ahmed.matach;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Watches the favourite teams' matches and posts Android notifications for
 * goals, kick-offs and a 30-minute pre-match reminder.
 *
 * It runs inside the app process only: while the app is open, and (through a
 * repeating alarm that wakes a short receiver) for as long as Android keeps
 * the process alive after the user leaves. A notification when the app has
 * been force-closed or swiped away would need a push server; there is none.
 */
public class MatchWatch extends BroadcastReceiver {

    static final String CHANNEL_ID = "matach-matches";
    static final String PREFS = "matach_watch";
    private static final String API = "https://webws.365scores.com/web/";
    private static final String Q = "appTypeId=5&langId=27&timezoneName=Africa%2FCairo&userCountryId=1";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try { tick(app); } catch (Throwable ignored) { }
            }
        }).start();
    }

    /** Called by the activity whenever favourites or switches change. */
    static void schedule(Context ctx, boolean active) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ctx, MatchWatch.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        if (!active) return;
        // a minute of tolerance is fine for goals and plenty for reminders
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 60000L,
                60000L, pi);
    }

    static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = nm.getNotificationChannel(CHANNEL_ID);
        if (ch == null) {
            ch = new NotificationChannel(CHANNEL_ID, "ماتشات فرقي", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("أهداف وبداية ماتشات الفرق المفضلة");
            nm.createNotificationChannel(ch);
        }
    }

    static void post(Context ctx, String title, String body, int id) {
        try {
            ensureChannel(ctx);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b = new Notification.Builder(ctx, CHANNEL_ID);
            } else {
                b = new Notification.Builder(ctx);
                b.setPriority(Notification.PRIORITY_DEFAULT);
            }
            b.setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(title == null ? "الماتش" : title)
                    .setContentText(body == null ? "" : body)
                    .setStyle(new Notification.BigTextStyle().bigText(body == null ? "" : body))
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setWhen(System.currentTimeMillis());
            nm.notify(id, b.build());
        } catch (Throwable ignored) { }
    }

    /* ---------- the actual check ---------- */

    static void tick(Context ctx) throws Exception {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString("teams", "[]");
        boolean goals = sp.getBoolean("goals", true);
        boolean kickoff = sp.getBoolean("kickoff", true);
        boolean remind = sp.getBoolean("remind", true);
        if (!goals && !kickoff && !remind) return;

        List<String> ids = new ArrayList<>();
        JSONArray arr = new JSONArray(raw);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.optJSONObject(i);
            if (t != null && t.has("id")) ids.add(String.valueOf(t.opt("id")));
        }
        if (ids.isEmpty()) return;

        SimpleDateFormat f = new SimpleDateFormat("dd/MM/yyyy", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Africa/Cairo"));
        String today = f.format(new Date());
        String url = API + "games/allscores/?" + Q + "&sports=1"
                + "&startDate=" + URLEncoder.encode(today, "UTF-8")
                + "&endDate=" + URLEncoder.encode(today, "UTF-8");
        String body = get(url);
        if (body == null) return;
        JSONObject root = new JSONObject(body);
        JSONArray games = root.optJSONArray("games");
        if (games == null) return;

        JSONObject seen = new JSONObject(sp.getString("seen", "{}"));
        JSONObject reminded = new JSONObject(sp.getString("reminded", "{}"));
        long now = System.currentTimeMillis();

        for (int i = 0; i < games.length(); i++) {
            JSONObject g = games.optJSONObject(i);
            if (g == null) continue;
            JSONObject home = g.optJSONObject("homeCompetitor");
            JSONObject away = g.optJSONObject("awayCompetitor");
            if (home == null || away == null) continue;
            String hid = String.valueOf(home.opt("id"));
            String aid = String.valueOf(away.opt("id"));
            if (!ids.contains(hid) && !ids.contains(aid)) continue;

            String key = String.valueOf(g.opt("id"));
            String statusText = String.valueOf(g.opt("statusText") == null ? "" : g.opt("statusText"));
            int group = g.optInt("statusGroup", 0);
            boolean live = group == 3;
            boolean ended = group == 4;
            boolean soon = !live && !ended;
            int hs = home.optInt("score", -1);
            int as = away.optInt("score", -1);
            String score = (hs >= 0 && as >= 0) ? (hs + "-" + as) : "";
            String label = str(home, "name") + " × " + str(away, "name");

            JSONObject prev = seen.optJSONObject(key);
            boolean wasLive = prev != null && prev.optBoolean("live", false);
            String prevScore = prev == null ? "" : prev.optString("score", "");

            if (live && goals && wasLive && !prevScore.isEmpty() && !score.isEmpty() && !prevScore.equals(score)) {
                post(ctx, "هدف! ⚽", label + " — " + score, key.hashCode());
            }
            if (live && kickoff && prev != null && !wasLive) {
                post(ctx, "الماتش بدأ", label, key.hashCode() + 1);
            }
            if (soon && remind && !reminded.optBoolean(key, false)) {
                String start = g.optString("startTime", "");
                long t = parseISO(start);
                if (t > 0) {
                    long mins = (t - now) / 60000L;
                    if (mins > 0 && mins <= 31) {
                        reminded.put(key, true);
                        SimpleDateFormat hh = new SimpleDateFormat("HH:mm", Locale.US);
                        hh.setTimeZone(TimeZone.getTimeZone("Africa/Cairo"));
                        post(ctx, "فاضل نص ساعة", label + " — " + hh.format(new Date(t)), key.hashCode() + 2);
                    }
                }
            }

            JSONObject rec = new JSONObject();
            rec.put("live", live);
            rec.put("score", score);
            rec.put("st", statusText);
            seen.put(key, rec);
        }

        // forget yesterday's games so the store cannot grow forever
        Iterator<String> it = seen.keys();
        List<String> drop = new ArrayList<>();
        while (it.hasNext()) {
            String k = it.next();
            if (seen.length() - drop.size() <= 80) break;
            drop.add(k);
        }
        for (String k : drop) seen.remove(k);

        sp.edit().putString("seen", seen.toString())
                .putString("reminded", reminded.toString()).apply();
    }

    private static String str(JSONObject o, String k) {
        String v = o.optString(k, "");
        return v == null ? "" : v;
    }

    private static long parseISO(String s) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("Africa/Cairo"));
            String t = s.length() >= 19 ? s.substring(0, 19) : s;
            return f.parse(t).getTime();
        } catch (Exception e) { return 0; }
    }

    private static String get(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(9000);
            c.setReadTimeout(9000);
            c.setRequestProperty("Cache-Control", "no-store");
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
