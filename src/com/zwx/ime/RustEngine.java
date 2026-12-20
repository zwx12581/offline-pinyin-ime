package com.zwx.ime;
import java.util.*;

/** Rust native candidate engine (Rust edition). Core decoding and
 *  candidate ranking run in libime_engine.so; personal learning,
 *  phrases and candidate governance stay in Engine.java and are
 *  overlaid on the Rust list. Any load/query failure returns
 *  null/empty and Engine falls back to the Java engine, so typing
 *  never breaks because of the native library. */
public final class RustEngine {
    private static final boolean LIB_OK;
    static {
        boolean ok;
        try { System.loadLibrary("ime_engine"); ok = true; }
        catch (Throwable t) { ok = false; }
        LIB_OK = ok;
    }
    private RustEngine() {}

    private static native boolean nativeLoad(byte[] lexicon, byte[] bigram);
    private static native boolean nativeReady();
    private static native String nativeCandidates(String code, String prev,
        int limit, boolean nine, int fuzzyFlags);

    public static boolean load(byte[] lexicon, byte[] bigram) {
        if (!LIB_OK || lexicon == null) return false;
        try { return nativeLoad(lexicon, bigram == null ? new byte[0] : bigram); }
        catch (Throwable t) { return false; }
    }

    public static boolean ready() {
        if (!LIB_OK) return false;
        try { return nativeReady(); } catch (Throwable t) { return false; }
    }

    /** Null on any failure/empty result: caller uses Java engine. */
    public static List<Engine.Cand> candidates(String code, String prev,
            int limit, boolean nine, int fuzzyFlags) {
        if (!LIB_OK) return null;
        try {
            String raw = nativeCandidates(code, prev == null ? "" : prev,
                limit, nine, fuzzyFlags);
            if (raw == null || raw.isEmpty()) return null;
            List<Engine.Cand> out = new ArrayList<>();
            for (String line : raw.split("\n")) {
                int tab = line.indexOf('\t');
                if (tab <= 0 || tab == line.length() - 1) continue;
                int consumed;
                try { consumed = Integer.parseInt(line.substring(0, tab)); }
                catch (NumberFormatException e) { continue; }
                out.add(new Engine.Cand(line.substring(tab + 1), consumed));
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }
}
