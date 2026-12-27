package com.owlshare.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small JSON reader and writer, so the same code runs on Android and on a plain JVM. */
public final class Json {
    private final String s;
    private int p;

    private Json(String s) { this.s = s; }

    public static final class Obj extends LinkedHashMap<String, Object> {
        public Obj set(String k, Object v) { if (v != null) put(k, v); return this; }
        public String str(String k) { Object v = get(k); return v == null ? "" : String.valueOf(v); }
        public String str(String k, String d) { Object v = get(k); return v == null ? d : String.valueOf(v); }
        public long num(String k) { return num(k, 0); }
        public long num(String k, long d) { Object v = get(k); return v instanceof Number ? ((Number) v).longValue() : d; }
        public double real(String k, double d) { Object v = get(k); return v instanceof Number ? ((Number) v).doubleValue() : d; }
        public boolean is(String k) { return Boolean.TRUE.equals(get(k)); }
        public boolean is(String k, boolean d) { Object v = get(k); return v instanceof Boolean ? (Boolean) v : d; }
        public Obj obj(String k) { Object v = get(k); return v instanceof Obj ? (Obj) v : new Obj(); }
        public Arr arr(String k) { Object v = get(k); return v instanceof Arr ? (Arr) v : new Arr(); }
        @Override public String toString() { return write(this); }
    }

    public static final class Arr extends ArrayList<Object> {
        public Arr() { }
        public Arr put(Object o) { add(o); return this; }
        public Obj obj(int i) { Object v = get(i); return v instanceof Obj ? (Obj) v : new Obj(); }
        @Override public String toString() { return write(this); }
    }

    public static Obj obj() { return new Obj(); }
    public static Arr arr() { return new Arr(); }

    public static Obj parseObj(String t) {
        Object o = parse(t);
        if (!(o instanceof Obj)) throw new IllegalArgumentException("not an object");
        return (Obj) o;
    }

    public static Object parse(String t) {
        Json j = new Json(t);
        Object v = j.value(0);
        j.ws();
        if (j.p != t.length()) throw new IllegalArgumentException("trailing text");
        return v;
    }

    private void ws() { while (p < s.length() && s.charAt(p) <= ' ') p++; }

    private char next() {
        if (p >= s.length()) throw new IllegalArgumentException("cut short");
        return s.charAt(p++);
    }

    private Object value(int depth) {
        if (depth > 64) throw new IllegalArgumentException("too deep");
        ws();
        char c = next();
        switch (c) {
            case '{': {
                Obj o = new Obj();
                ws();
                if (p < s.length() && s.charAt(p) == '}') { p++; return o; }
                while (true) {
                    ws();
                    if (next() != '"') throw new IllegalArgumentException("key");
                    String k = string();
                    ws();
                    if (next() != ':') throw new IllegalArgumentException("colon");
                    o.put(k, value(depth + 1));
                    ws();
                    char d = next();
                    if (d == '}') return o;
                    if (d != ',') throw new IllegalArgumentException("comma");
                }
            }
            case '[': {
                Arr a = new Arr();
                ws();
                if (p < s.length() && s.charAt(p) == ']') { p++; return a; }
                while (true) {
                    a.add(value(depth + 1));
                    ws();
                    char d = next();
                    if (d == ']') return a;
                    if (d != ',') throw new IllegalArgumentException("comma");
                }
            }
            case '"': return string();
            case 't': word("rue"); return Boolean.TRUE;
            case 'f': word("alse"); return Boolean.FALSE;
            case 'n': word("ull"); return null;
            default:
                int b = --p;
                while (p < s.length() && "+-.0123456789eE".indexOf(s.charAt(p)) >= 0) p++;
                String n = s.substring(b, p);
                if (n.isEmpty()) throw new IllegalArgumentException("value");
                if (n.indexOf('.') < 0 && n.indexOf('e') < 0 && n.indexOf('E') < 0) return Long.valueOf(n);
                return Double.valueOf(n);
        }
    }

    private void word(String w) {
        if (!s.startsWith(w, p)) throw new IllegalArgumentException("word");
        p += w.length();
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            c = next();
            switch (c) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    if (p + 4 > s.length()) throw new IllegalArgumentException("escape");
                    b.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                    p += 4;
                    break;
                default: b.append(c);
            }
        }
    }

    public static String write(Object o) {
        StringBuilder b = new StringBuilder();
        write(b, o);
        return b.toString();
    }

    private static void write(StringBuilder b, Object o) {
        if (o == null) b.append("null");
        else if (o instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (o instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object x : (List<?>) o) {
                if (!first) b.append(',');
                first = false;
                write(b, x);
            }
            b.append(']');
        } else if (o instanceof Double || o instanceof Float) {
            double d = ((Number) o).doubleValue();
            b.append(Double.isNaN(d) || Double.isInfinite(d) ? "0" : String.valueOf(d));
        } else if (o instanceof Number || o instanceof Boolean) b.append(o);
        else quote(b, String.valueOf(o));
    }

    private static void quote(StringBuilder b, String t) {
        b.append('"');
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < ' ' || c == 0x2028 || c == 0x2029 || c == '<') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }
}
