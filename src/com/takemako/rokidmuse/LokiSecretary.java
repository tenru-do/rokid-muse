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

    static String navHud(JSONObject transit, int detail) {
        if (transit == null || !transit.optBoolean("navigationActive", false)) return "";
        String instruction = transit.optString("instruction", "").trim();
        String extra = transit.optString("detail", "").trim();
        String distance = transit.optString("nextDistance", "").trim();
        String arrival = transit.optString("arrival", "").trim();
        if (arrival.isEmpty()) arrival = transit.optString("routeArrival", "").trim();
        String remainingDistance = transit.optString("totalRemainingDistance", "").trim();
        String remainingDuration = transit.optString("totalRemainingDuration", "").trim();
        String destination = compactDestination(transit.optString("routeDestination", "").trim());
        if (destination.isEmpty()) destination = compactDestination(transit.optString("destination", "").trim());
        String road = transit.optString("currentRoad", "").trim();
        String nextInstruction = transit.optString("afterNextInstruction", "").trim();
        String nextDistance = transit.optString("afterNextDistance", "").trim();
        String nextDuration = transit.optString("afterNextDuration", "").trim();
        String mode = transit.optString("routeMode", "").trim();
        String phase = transit.optString("phase", "").trim();
        String segment = transit.optString("segmentDestination", "").trim();
        String transport = transit.optString("transportSummary", "").trim();
        double speed = transit.optDouble("speed", -1.0);
        long locationTime = transit.optLong("locationTime", 0L);
        boolean speedUsable = locationTime <= 0L || System.currentTimeMillis() - locationTime <= 180000L;
        String speedLabel = speed < 0.0 || !speedUsable
                ? "-- km/h"
                : speed * 3.6 < 10.0
                        ? String.format(Locale.JAPAN, "%.1f km/h", speed * 3.6)
                        : String.format(Locale.JAPAN, "%.0f km/h", speed * 3.6);
        StringBuilder out = new StringBuilder();
        String summary = joinSlash(remainingDuration, remainingDistance, arrival);
        if (!summary.isEmpty()) out.append("最終 ").append(summary);
        if (!destination.isEmpty()) appendLine(out, "目的地 " + destination);
        if ("bicycling".equals(mode)) {
            String metric = distance.isEmpty() ? "距離確認中" : distance + "先";
            appendLine(out, (distanceLooksSoon(distance) ? "まもなく：" : "次：") + limit(chooseInstruction(instruction, extra, distance), 36));
            appendLine(out, metric + "  " + speedLabel);
        } else {
            if (!transport.isEmpty()) appendLine(out, limit(transport, 30));
            else {
                String next = distance.isEmpty() ? (segment.isEmpty() ? "" : segment) : distance;
                String first = next.isEmpty() ? speedLabel : "次 " + limit(next, 16) + "  " + speedLabel;
                appendLine(out, first);
            }
            String guidance = chooseInstruction(instruction, extra, distance);
            if (!road.isEmpty()
                    && !guidance.contains(road)
                    && (guidance.contains("進む") || guidance.contains("直進"))) {
                guidance = "現 " + limit(road, 10);
            }
            if (!guidance.isEmpty() && !guidance.equals(arrival)) appendLine(out, limit(guidance, 52));
            if (detail >= 1 && !extra.isEmpty() && !extra.equals(instruction) && !extra.equals(guidance)) {
                appendLine(out, limit(extra, 48));
            }
        }
        if (detail >= 1 && (!nextInstruction.isEmpty() || !nextDistance.isEmpty() || !nextDuration.isEmpty())) {
            String following = joinSlash(nextDistance, nextDuration);
            if (!nextInstruction.isEmpty()) {
                following = following.isEmpty()
                        ? limit(nextInstruction, 32)
                        : following + " " + limit(nextInstruction, 32);
            }
            if (!following.isEmpty()) appendLine(out, following);
        }
        JSONObject journey = transit.optJSONObject("journey");
        if (journey != null) {
            String ride = journey.optString("rideHeading", "").trim();
            if (ride.isEmpty()) ride = journey.optString("heading", "").trim();
            if (!ride.isEmpty()) appendLine(out, limit(ride, 36));
            String action = journey.optString("action", "").trim();
            if (!action.isEmpty()) appendLine(out, limit(action, 28));
        }
        if (detail >= 2) {
            if (!road.isEmpty() && out.indexOf(road) < 0) appendLine(out, "現在 " + limit(road, 18));
            if (!mode.isEmpty()) {
                appendLine(out, modeLabel(mode) + (phase.isEmpty() ? "" : "  " + phaseLabel(phase)));
            }
            if (!segment.isEmpty() && transport.isEmpty()) appendLine(out, "区間 " + limit(segment, 18));
        }
        return out.toString().trim();
    }

    private static String chooseInstruction(String primary, String secondary, String distance) {
        String chosen = primary;
        if (looksLikeAction(secondary) && !looksLikeAction(primary)) chosen = secondary;
        if (chosen.isEmpty()) chosen = secondary;
        if (!distance.isEmpty() && chosen.startsWith(distance)) {
            chosen = chosen.substring(distance.length()).replaceFirst("^[\\s・·,、:：\\-]+", "").trim();
        }
        if ("Googleマップ画面共有".equals(chosen) || "MAP ナビゲーション".equals(chosen)) return "";
        return chosen;
    }

    private static boolean looksLikeAction(String value) {
        return value != null
                && value.matches("(?is).*(?:進む|直進|右折|左折|曲が|方向|方面|乗換|乗り換え|下車|降り|乗車|出口|到着しました).*");
    }

    private static boolean distanceLooksSoon(String distance) {
        if (distance == null || distance.isEmpty()) return false;
        try {
            String digits = distance.replaceAll("[^0-9.]", "");
            if (digits.isEmpty()) return false;
            double value = Double.parseDouble(digits);
            if (distance.contains("km")) value *= 1000.0;
            return value <= 30.0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String compactDestination(String text) {
        if (text == null) return "";
        String value = text.trim().replaceFirst("(?s)[\\r\\n].*$", "");
        value = value.replaceFirst("[\\s,、（(]*〒.*$", "").trim();
        return limit(value, 22);
    }

    private static String joinSlash(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty()) continue;
            if (out.length() > 0) out.append('/');
            out.append(part.trim());
        }
        return out.toString();
    }

    private static void appendLine(StringBuilder out, String line) {
        if (line == null || line.isEmpty()) return;
        if (out.length() > 0) out.append('\n');
        out.append(line);
    }

    private static String joinParts(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty()) continue;
            if (out.length() > 0) out.append(" / ");
            out.append(part.trim());
        }
        return out.toString();
    }

    private static String limit(String text, int max) {
        if (text == null) return "";
        String value = text.trim();
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    private static String modeLabel(String mode) {
        if ("walking".equals(mode)) return "徒歩";
        if ("bicycling".equals(mode)) return "自転車";
        if ("driving".equals(mode)) return "車";
        if ("transit".equals(mode)) return "公共交通";
        return mode;
    }

    private static String phaseLabel(String phase) {
        if ("FIRST_MILE".equals(phase)) return "駅まで";
        if ("BOARDING".equals(phase)) return "乗車待ち";
        if ("TRANSIT_LEG".equals(phase)) return "乗車中";
        if ("LAST_MILE".equals(phase)) return "駅から";
        return phase;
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
