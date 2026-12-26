package com.takemako.rokidmuse;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Formats the Loki-style glasses status lines: date, time, charge, steps, calories. */
final class HudStatus {
    private static final Pattern STEPS =
            Pattern.compile("(?:歩数\\s*|歩:|steps:)\\s*([0-9]{1,7})");

    private HudStatus() {}

    static String dateTimeLine() {
        Date now = new Date();
        String date = new SimpleDateFormat("yyyy/M/d", Locale.JAPAN).format(now);
        String time = new SimpleDateFormat("HH:mm", Locale.JAPAN).format(now);
        String[] days = {"日", "月", "火", "水", "木", "金", "土"};
        Calendar calendar = Calendar.getInstance(Locale.JAPAN);
        String dow = days[Math.max(0, Math.min(6, calendar.get(Calendar.DAY_OF_WEEK) - 1))];
        return date + "(" + dow + ") " + time;
    }

    static String batteryLine(Context context) {
        try {
            Intent battery =
                    context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return "--%";
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            String percent =
                    (level < 0 || scale <= 0)
                            ? "--%"
                            : Math.round((level * 100.0f) / scale) + "%";
            if (status == BatteryManager.BATTERY_STATUS_FULL) return percent + " 満充電";
            if (status == BatteryManager.BATTERY_STATUS_CHARGING || plugged > 0) {
                return percent + " 充電中";
            }
            return percent;
        } catch (Exception e) {
            return "--%";
        }
    }

    static String healthLine(String compact, JSONObject energy) {
        return healthLine(compact, 0L, energy);
    }

    static String healthLine(String compact, long stepsAt, JSONObject energy) {
        long now = System.currentTimeMillis();
        long steps = parseSteps(compact);
        String walking = "歩数 " + (steps < 0 ? "--" : Long.toString(steps));
        if (steps >= 0 && stepsAt > 0 && now - stepsAt > 300000L) {
            walking += "(" + Math.max(0L, (now - stepsAt) / 60000L) + "分前)";
        }
        if (energy == null) return walking + "  収支 --";
        int balance = energy.optInt("balanceKcal", Integer.MIN_VALUE);
        String source = energy.optString("source", "");
        boolean sdk = "HEALBE_SDK".equals(source);
        long at = energy.optLong("observedAt");
        if (sdk && energy.optLong("measuredAt") <= 0) return walking + "  収支 --";
        if (balance == Integer.MIN_VALUE
                || balance < -15000
                || balance > 15000
                || at <= 0
                || !(source.equals("HEALBE_SCREEN")
                        || source.equals("HEALBE_NOTIFICATION")
                        || source.equals("HEALBE_SDK"))) {
            return walking + "  収支 --";
        }
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN).format(new Date(now));
        String energyDay = new SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN).format(new Date(at));
        if (now < at || !today.equals(energy.optString("date")) || !today.equals(energyDay)) {
            return walking + "  収支 --";
        }
        return walking + "  収支" + (balance > 0 ? "+" : "") + balance + "kcal";
    }

    static long parseSteps(String compact) {
        if (compact == null) return -1L;
        Matcher matcher = STEPS.matcher(compact.trim());
        if (!matcher.find()) return -1L;
        try {
            long value = Long.parseLong(matcher.group(1));
            return value <= 200000L ? value : -1L;
        } catch (Exception e) {
            return -1L;
        }
    }
}
