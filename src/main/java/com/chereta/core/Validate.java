package com.chereta.core;

import java.math.BigInteger;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Input validation with the same rules and error codes as the original server. */
public final class Validate {
    private Validate() {}

    public static String str(Object v, int min, int max, String code) {
        if (!(v instanceof String)) throw ApiException.bad(code);
        String s = ((String) v).strip();
        if (s.length() < min || s.length() > max) throw ApiException.bad(code);
        return s;
    }

    /** Integer in [min,max]; accepts JSON integers and digit-only strings. */
    public static long integer(Object v, long min, long max, String code) {
        Object n = v;
        if (v instanceof String s && s.matches("\\d{1,18}")) n = Long.parseLong(s);
        long x;
        if (n instanceof Integer || n instanceof Long || n instanceof Short) x = ((Number) n).longValue();
        else if (n instanceof Double d && !d.isInfinite() && !d.isNaN() && d == Math.floor(d) && Math.abs(d) < 9e15) x = d.longValue();
        else if (n instanceof BigInteger) throw ApiException.bad(code);
        else throw ApiException.bad(code);
        if (x < min || x > max) throw ApiException.bad(code);
        return x;
    }

    /** JS-style truthiness of a JSON value. */
    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof Number n) return n.doubleValue() != 0;
        return true;
    }

    public static String slice(Object v, int max) {
        if (!(v instanceof String)) return "";
        String s = ((String) v).strip();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Ethiopian mobile number -> 9 digits (7xxxxxxxx / 9xxxxxxxx), or null. */
    public static String normPhone(Object v) {
        String d = v == null ? "" : String.valueOf(v).replaceAll("\\D", "");
        if (d.startsWith("251")) d = d.substring(3);
        if (d.startsWith("0")) d = d.substring(1);
        return d.matches("[79]\\d{8}") ? d : null;
    }

    public static String userName(Object v) {
        String s = str(v, 3, 30, "bad_username").toLowerCase();
        if (!s.matches("[a-z0-9._-]+") || !s.matches(".*[a-z].*")) throw ApiException.bad("bad_username");
        return s;
    }

    public static boolean okPassword(Object p) { return p instanceof String s && s.length() >= 8 && s.length() <= 100; }

    public static long id(String v) {
        try { return Long.parseLong(v); } catch (NumberFormatException e) { return -1; }
    }

    public record Image(String mime, byte[] data) {}

    /** Decodes a data:image/(jpeg|png|webp);base64,... URL and checks the file signature. */
    public static Image decodeImage(Object url, int maxBytes) {
        if (!(url instanceof String s)) throw ApiException.bad("bad_photo");
        String ext = null;
        for (String e : List.of("jpeg", "png", "webp")) if (s.startsWith("data:image/" + e + ";base64,")) ext = e;
        if (ext == null) throw ApiException.bad("bad_photo");
        String b64 = s.substring(("data:image/" + ext + ";base64,").length());
        byte[] buf;
        try { buf = Base64.getDecoder().decode(b64); } catch (IllegalArgumentException e) { throw ApiException.bad("bad_photo"); }
        if (buf.length < 100 || buf.length > maxBytes) throw ApiException.bad("photo_big");
        boolean ok = switch (ext) {
            case "jpeg" -> (buf[0] & 0xff) == 0xff && (buf[1] & 0xff) == 0xd8;
            case "png" -> (buf[0] & 0xff) == 0x89 && buf[1] == 'P' && buf[2] == 'N' && buf[3] == 'G';
            default -> buf[0] == 'R' && buf[1] == 'I' && buf[2] == 'F' && buf[3] == 'F' && buf[8] == 'W' && buf[9] == 'E' && buf[10] == 'B' && buf[11] == 'P';
        };
        if (!ok) throw ApiException.bad("bad_photo");
        return new Image("image/" + ext, buf);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> body(Map<String, Object> b) { return b == null ? Map.of() : b; }
}
