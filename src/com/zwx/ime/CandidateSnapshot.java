package com.zwx.ime;

/** Candidate snapshot guard:
 *  a pick must be validated against the session snapshot it was
 *  rendered from -- generation, raw composing code and edit cursor.
 *  A stale tap (refresh raced the finger) is rejected and the
 *  candidate row re-renders instead of committing wrong text,
 *  which is the class behind pinyin+hanzi double-commit bugs). */
final class CandidateSnapshot {
    final int gen;
    final String comp;
    final int editPos;
    CandidateSnapshot(int gen, String comp, int editPos) {
        this.gen = gen;
        this.comp = comp == null ? "" : comp;
        this.editPos = editPos;
    }
    /** True when the visible candidates still belong to the current
     *  composing state. Empty composing (association / email suffix
     *  rows) is always valid: there is no code to mismatch. */
    boolean matches(String currentComp, int currentEditPos) {
        String cur = currentComp == null ? "" : currentComp;
        if (comp.isEmpty() && cur.isEmpty()) return true;
        return comp.equals(cur);
    }
}
