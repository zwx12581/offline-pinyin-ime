package com.zwx.ime;

/** Guards pick-again （选错重选） against the editor's own selection
 *  echoes after OUR delete (v2.7.11 field bug: deleting a committed
 *  character auto-selected the previous one, despite the v2.7.9
 *  1.5s suppression window).
 *
 *  Why the window alone failed: stampDelete() ran AFTER
 *  deleteSurroundingText()/commitText(), but many editors deliver
 *  onUpdateSelection synchronously DURING that call -- the echo
 *  arrived before the window existed, reselect opened, and
 *  highlightReselect() setSelection() highlighted the previous
 *  character. Composing-pinyin deletes never stamped at all.
 *
 *  Fix, two layers:
 *  (1) stamp BEFORE any editor mutation (every delete path);
 *  (2) state check, not just time: remember the cursor position
 *      the delete is expected to land on; a selection event that
 *      MOVES the cursor exactly onto that landing spot within 5s
 *      is our echo however late it arrives. A genuine tap that
 *      does not move the cursor (tap on the character ending at
 *      the cursor) is never suppressed by layer 2. */
public class DeleteEchoGuard {
    private long windowUntil = 0;
    private long stampAt = 0;
    private int expectedPos = -1;

    /** Call BEFORE deleting. prePos = cursor/selection start before
     *  the delete (-1 if unknown), cut = chars that will vanish
     *  before it. */
    public void stampDelete(int prePos, int cut, long now) {
        stampAt = now;
        windowUntil = now + 1500;
        expectedPos = prePos >= 0 ? Math.max(0, prePos - Math.max(0, cut)) : -1;
    }

    /** Final interaction spec (2026-12-16): a tap in the editor is
     *  ONLY cursor placement (start==end) -- insert between
     *  characters, never auto-select, never open pick-again.
     *  Pick-again opens only on a real selection (long-press /
     *  drag, start!=end) or the explicit 改错字 entry. */
    public static boolean opensReselect(int start,int end,boolean suppressed){
        return start!=end&&!suppressed;
    }

    public boolean shouldSuppress(int oldStart, int oldEnd,
                                  int newStart, int newEnd, long now) {
        if (now < windowUntil) return true;
        boolean moved = oldStart != newStart || oldEnd != newEnd;
        return moved && expectedPos >= 0 && now - stampAt < 5000
            && newStart == expectedPos && newEnd == expectedPos;
    }
}
