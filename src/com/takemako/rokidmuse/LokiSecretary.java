package com.takemako.rokidmuse;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Formats 電脳秘書ロキ phone snapshots for the Muse glasses HUD and chat. */
final class LokiSecretary {
    private LokiSecretary() {}

    static String weatherLine(JSONObject weather) {
        if (weather == null) return "天気 --";
        String condition = weather.optString("condition", "").trim();
        String temperature = weather.optString("temperature", "").trim();
        if (condition.isEmpty() && temperature.isEmpty()) return "天気 --";
        StringBuilder line = new StringBuilder("天気 ");
        line.append(condition.isEmpty() ? "--" : condition);
        if (!temperature.isEmpty()) line.append(' ').append(temperature).append("℃");
        long updated = weather.optLong("time", 0L);
        if (updated > 0L && System.currentTimeMillis() - updated > 7200000L) {
            line.append(" old");
        }
        return line.toString();
    }

    static String placeLine(JSONObject weather, JSONObject transit) {
        if (transit != null) {
            if (transit.optBoolean("navigationActive", false)) {
                String instruction = transit.optString("instruction", "").trim();
                String distance = transit.optString("nextDistance", "").trim();
                if (!instruction.isEmpty()) {
                    String nav = "ナビ " + instruction + (distance.isEmpty() ? "" : " " + distance);
                    return nav.length() > 24 ? nav.substring(0, 23) + "…" : nav;
                }
            }
            String compact = transit.optString("topCompact", "").trim();
            long at = transit.optLong("topTime", transit.optLong("time", 0L));
            if (!compact.isEmpty() && at > 0L && System.currentTimeMillis() - at <= 900000L) {
                if (compact.length() > 23) compact = compact.substring(0, 22) + "…";
                return compact.startsWith("交通 ") ? compact : "交通 " + compact;
            }
        }
        String location = weather == null ? "" : weather.optString("location", "").trim();
        if (location.isEmpty()) return "現在地 --";
        if (location.length() > 20) location = location.substring(0, 19) + "…";
        return "現在地 " + location;
    }

    static String weatherDetail(JSONObject weather) {
        if (weather == null) return "天気をまだ取得できていません。スマホのロキ接続を確認してください。";
        StringBuilder out = new StringBuilder("【天気】\n");
        out.append(weather.optString("location", "現在地不明")).append('\n');
        out.append(weatherLine(weather).replace("天気 ", ""));
        String feels = weather.optString("feelsLike", "").trim();
        if (!feels.isEmpty()) out.append("  体感 ").append(feels).append("℃");
        JSONObject forecast = weather.optJSONObject("forecast");
        if (forecast != null) {
            out.append('\n').append(forecast.optString("condition", ""));
            String high = forecast.optString("high", forecast.optString("max", ""));
            String low = forecast.optString("low", forecast.optString("min", ""));
            if (!high.isEmpty() || !low.isEmpty()) {
                out.append("  ").append(low).append("〜").append(high).append("℃");
            }
        }
        return out.toString().trim();
    }

    static String healthDetail(String compact, long stepsAt, JSONObject energy) {
        return "【歩数とカロリー】\n" + HudStatus.healthLine(compact, stepsAt, energy);
    }

    static String scheduleDetail(JSONObject schedule) {
        if (schedule == null) return "予定をまだ取得できていません。スマホのロキ接続を確認してください。";
        JSONArray events = schedule.optJSONArray("events");
        String date = schedule.optString("date", "");
        StringBuilder out = new StringBuilder("【予定】");
        if (!date.isEmpty()) out.append(' ').append(date);
        out.append('\n');
        if (events == null || events.length() == 0) {
            out.append("今日の予定はありません。");
            return out.toString();
        }
        SimpleDateFormat time = new SimpleDateFormat("HH:mm", Locale.JAPAN);
        for (int i = 0; i < events.length() && i < 8; i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null) continue;
            if (event.optBoolean("allDay", false)) {
                out.append("終日  ");
            } else {
                long begin = event.optLong("begin", 0L);
                out.append(begin > 0L ? time.format(new Date(begin)) : "--:--").append("  ");
            }
            out.append(event.optString("title", "予定"));
            String location = event.optString("location", "").trim();
            if (!location.isEmpty()) out.append("  ").append(location);
            out.append('\n');
        }
        return out.toString().trim();
    }

    static String navDetail(JSONObject transit, JSONObject weather) {
        if (transit == null) return "ナビと交通をまだ取得できていません。スマホのロキ接続を確認してください。";
        StringBuilder out = new StringBuilder("【ナビと交通】\n");
        out.append(placeLine(weather, transit)).append('\n');
        if (transit.optBoolean("navigationActive", false)) {
            out.append("案内中");
            String destination = transit.optString("routeDestination", "").trim();
            if (!destination.isEmpty()) out.append("  ").append(destination);
            out.append('\n');
            String instruction = transit.optString("instruction", "").trim();
            if (!instruction.isEmpty()) out.append(instruction);
            String distance = transit.optString("nextDistance", "").trim();
            if (!distance.isEmpty()) out.append("  ").append(distance);
            String arrival = transit.optString("arrival", "").trim();
            if (!arrival.isEmpty()) out.append("\n到着 ").append(arrival);
        } else {
            out.append("案内は止まっています。");
        }
        return out.toString().trim();
    }

    static String newsDetail(JSONObject news) {
        if (news == null) return "ニュースをまだ取得できていません。スマホのロキ接続を確認してください。";
        JSONArray articles = news.optJSONArray("articles");
        StringBuilder out = new StringBuilder("【ニュース】\n");
        if (articles == null || articles.length() == 0) {
            out.append("新しい見出しはありません。");
            return out.toString();
        }
        for (int i = 0; i < articles.length() && i < 5; i++) {
            JSONObject article = articles.optJSONObject(i);
            if (article == null) continue;
            out.append(i + 1).append(". ").append(article.optString("title", "")).append('\n');
        }
        return out.toString().trim();
    }

    static String mailDetail(JSONObject mail) {
        if (mail == null) return "メールをまだ取得できていません。スマホのロキ接続を確認してください。";
        JSONArray mails = mail.optJSONArray("mails");
        StringBuilder out = new StringBuilder("【メール】\n");
        if (mails == null || mails.length() == 0) {
            out.append("新しいメール候補はありません。");
            return out.toString();
        }
        for (int i = 0; i < mails.length() && i < 5; i++) {
            JSONObject item = mails.optJSONObject(i);
            if (item == null) continue;
            String from = item.optString("from_or_title", item.optString("from", "")).trim();
            String title = item.optString("title", item.optString("summary", "")).trim();
            if (!from.isEmpty() && !title.startsWith(from)) out.append(from).append("  ");
            out.append(title.isEmpty() ? (from.isEmpty() ? "メール" : from) : title).append('\n');
        }
        return out.toString().trim();
    }

    static String morningDetail(JSONObject morning) {
        if (morning == null) return "朝のまとめをまだ取得できていません。スマホのロキ接続を確認してください。";
        String script = morning.optString("script", morning.optString("summary", "")).trim();
        if (script.isEmpty()) return "【朝のまとめ】\nまだ準備できていません。";
        if (script.length() > 700) script = script.substring(0, 700) + "…";
        return "【朝のまとめ】\n" + script;
    }

    static String contextBlock(
            JSONObject weather,
            String healthCompact,
            long healthAt,
            JSONObject energy,
            JSONObject schedule,
            JSONObject transit) {
        StringBuilder out = new StringBuilder();
        out.append("これはスマホの電脳秘書ロキが持っている最新情報です。");
        out.append("天気、歩数、カロリー、予定、現在地、ナビ、交通を聞かれたら、この情報を優先して短く答えてください。");
        out.append("情報が -- の項目は未取得だと伝え、推測で埋めないでください。\n");
        out.append(weatherLine(weather)).append('\n');
        out.append(HudStatus.healthLine(healthCompact, healthAt, energy)).append('\n');
        out.append(placeLine(weather, transit)).append('\n');
        if (schedule != null) {
            String detail = scheduleDetail(schedule).replace("【予定】", "予定");
            if (detail.length() > 280) detail = detail.substring(0, 280) + "…";
            out.append(detail);
        }
        return out.toString();
    }
}
