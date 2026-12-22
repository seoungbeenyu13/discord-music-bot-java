package com.remindbot.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Gson 을 쓰는 작은 JSON 읽기/쓰기 도우미.
 */
public final class Json {
    private static final Gson PRETTY = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private Json() {}

    /** 파싱 실패(깨진 JSON·빈 문자열)면 null. */
    public static JsonElement parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return JsonParser.parseString(text);
        } catch (Exception e) {
            return null;
        }
    }

    public static JsonObject parseObject(String text) {
        JsonElement element = parse(text);
        if (element != null && element.isJsonObject()) {
            return element.getAsJsonObject();
        }
        return null;
    }

    /** 문자열 앞부분부터 JSON 하나만 읽는다 (뒤에 다른 텍스트가 붙어 있어도 성공). */
    public static JsonElement parsePrefix(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            com.google.gson.stream.JsonReader reader =
                    new com.google.gson.stream.JsonReader(new StringReader(text));
            reader.setStrictness(com.google.gson.Strictness.LENIENT);
            JsonElement element = JsonParser.parseReader(reader);
            return element;
        } catch (Exception e) {
            return null;
        }
    }

    public static JsonObject readFile(Path path) {
        try {
            if (!Files.isReadable(path)) {
                return null;
            }
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return parseObject(text);
        } catch (IOException e) {
            return null;
        }
    }

    /** 임시 파일에 쓴 뒤 원자적으로 바꿔치기한다. */
    public static boolean writeFile(Path path, JsonElement json) {
        Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(tmp, PRETTY.toJson(json), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 무시
            }
            return false;
        }
    }

    // ----- 값 읽기 도우미 -----

    public static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return "";
        }
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) {
            return "";
        }
        try {
            return element.getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static String strOrNull(JsonObject obj, String key) {
        String value = str(obj, key);
        return value.isEmpty() ? null : value;
    }

    public static Long longOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        try {
            if (element.isJsonPrimitive()) {
                String text = element.getAsString().replace(",", "").strip();
                if (text.isEmpty()) {
                    return null;
                }
                return Long.parseLong(text);
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    public static long longOr(JsonObject obj, String key, long defaultValue) {
        Long value = longOrNull(obj, key);
        return value == null ? defaultValue : value;
    }

    public static Double doubleOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        try {
            if (element.isJsonPrimitive()) {
                double value = element.getAsDouble();
                if (Double.isFinite(value)) {
                    return value;
                }
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    public static double doubleOr(JsonObject obj, String key, double defaultValue) {
        Double value = doubleOrNull(obj, key);
        return value == null ? defaultValue : value;
    }

    public static Double coerceDouble(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        try {
            if (element.isJsonPrimitive()) {
                double value = element.getAsDouble();
                return Double.isFinite(value) ? value : null;
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    public static Double coerceDouble(String text) {
        if (text == null) {
            return null;
        }
        try {
            double value = Double.parseDouble(text.strip());
            return Double.isFinite(value) ? value : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static JsonArray array(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement element = obj.get(key);
        if (element != null && element.isJsonArray()) {
            return element.getAsJsonArray();
        }
        return null;
    }

    public static JsonObject object(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement element = obj.get(key);
        if (element != null && element.isJsonObject()) {
            return element.getAsJsonObject();
        }
        return null;
    }
}
