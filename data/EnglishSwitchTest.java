// English trailing-space test (v2.7.21): type English, switch back
// to 9-key Chinese -> committed exactly as typed, no invented space.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/CommitPolicy.java data/EnglishSwitchTest.java
//   java -cp /tmp/ptest EnglishSwitchTest   (run from repo root)
import com.zwx.ime.*;
import java.nio.file.*;
public class EnglishSwitchTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
  public static void main(String[] a)throws Exception{
    // simulate: type "hello" in English assoc mode, tap 中/英 back to
    // 9-key -> settle commit (userSpace=false)
    String typed="hello";
    String committed=CommitPolicy.englishText(typed,false);
    check(committed.equals("hello"),"switch to 9-key: 'hello' no trailing space");
    check(!committed.endsWith(" "),"switch commit does not end with space");
    // explicit space key / candidate tap still adds one space
    check(CommitPolicy.englishText(typed,true).equals("hello "),
          "space key / candidate tap: one trailing space kept");
    // word already ending as typed is untouched on switch
    check(CommitPolicy.englishText("don't",false).equals("don't"),
          "apostrophe word unchanged on switch");
    // wiring: every switch/settle path goes through commitAllComposing,
    // which must settle with userSpace=false; only SPACE uses pickFirst()
    String src=Files.readString(Path.of("src/com/zwx/ime/ImeService.java"));
    check(src.contains("pickFirst(false); // settle only"),
          "commitAllComposing settles without space");
    check(src.contains("case \"LANG\":\n                if(composing.length()>0)commitAllComposing();"),
          "LANG (back to 9-key Chinese) settles via commitAllComposing");
    check(src.contains("private void setInputKind(int kind,boolean nineLayout){\n        if(composing.length()>0)commitAllComposing();"),
          "layout menu switch settles via commitAllComposing");
    check(src.contains("if(on){if(composing.length()>0)commitAllComposing();"),
          "handwriting switch settles via commitAllComposing");
    check(src.contains("if(composing.length()>0)pickFirst();else commit(\" \");"),
          "space key keeps explicit-space commit");
    check(!src.contains("cand.text+\" \""),
          "no unconditional english +space left in pick()");
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
