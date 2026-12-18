package com.zwx.ime;

/** When an English word gets a trailing space (v2.7.21).
 *  Only an explicit user action adds one: pressing the space key, or
 *  tapping an English candidate (conventional word completion).
 *  Settling the composing text because the user switched layout /
 *  language / input kind, opened handwriting, pressed enter or a
 *  punctuation key must commit the word EXACTLY as typed — switching
 *  back to the 9-key Chinese layout used to append a space the user
 *  never typed. Pure logic, desktop-testable. */
public final class CommitPolicy{
    private CommitPolicy(){}
    public static String englishText(String text,boolean userAskedSpace){
        return userAskedSpace?text+" ":text;
    }
    /** English typed but no candidate tapped, then 中/英 back to
     *  Chinese 9-key (v2.7.30): the candidate row's FIRST English
     *  word commits directly, NO trailing space, typing continues
     *  in Chinese right after it. With association off the row is
     *  empty and the typed word itself is the first candidate. */
    public static String switchEnglishText(String firstCandidate,String typed){
        if(firstCandidate!=null&&!firstCandidate.isEmpty())return firstCandidate;
        return typed==null?"":typed;
    }
}
