// v2.7.28: hao'de (42633) candidates + left-column default pinyin
// follows habit/common/context, not length/alphabet.
// Run: javac -encoding UTF-8 -d /tmp/ndt src/com/zwx/ime/Engine.java data/NineDefaultTest.java
//      java -Dfile.encoding=UTF-8 -cp /tmp/ndt NineDefaultTest app/assets/lexicon.tsv.gz std
import com.zwx.ime.*;import java.io.*;import java.util.*;
public class NineDefaultTest{
 static int fail=0;
 static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
 public static void main(String[] a)throws Exception{
  Engine e=new Engine();e.load(new FileInputStream(a[0]));
  e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
  String label=a.length>1?a[1]:"";
  List<String> c=e.candidates9("42633","",30);
  check(!c.isEmpty()&&c.get(0).equals("好的"),label+" 42633 first=好的 "+c.subList(0,Math.min(4,c.size())));
  check(e.bestPy9("42633","").equals("hao'de"),label+" 42633 py=hao'de got "+e.bestPy9("42633",""));
  List<String> col=e.syllableColumnOptions(new String[]{"hao","de"},0,true,"");
  check(!col.isEmpty()&&col.get(0).equals("hao"),label+" left col first=hao "+col.subList(0,Math.min(6,col.size())));
  // common readings near top, alphabetical strangers not leading
  check(col.indexOf("gao")>=0&&col.indexOf("gao")<=4,label+" gao near top idx="+col.indexOf("gao"));
  // single-syllable code: display matches first candidate's syllable
  for(String code:new String[]{"426","94264","826","64426","5394","33"}){
    List<String> cc=e.candidates9(code,"",30);
    check(!cc.isEmpty(),label+" "+code+" cands non-empty first="+(cc.isEmpty()?"":cc.get(0))+" py="+e.bestPy9(code,""));
  }
  check(e.bestPy9("426","").equals("hao"),label+" 426 default hao got "+e.bestPy9("426",""));
  // v2.7.29: dia syllable was missing from LEGAL and 嗲 was mis-mapped to die
  check(Engine.isLegalSyllable("dia"),label+" dia legal");
  check(e.candidates("dia","",30).contains("嗲"),label+" dia cands contain 嗲 "+e.candidates("dia","",10));
  check(e.candidates9("342","",30).contains("嗲")||e.syllableColumnOptions(new String[]{"dia"},0,true,"").contains("dia"),label+" 342 reachable dia py="+e.bestPy9("342","")+" cands="+e.candidates9("342","",10));
  check(e.candidates("diashengdiaqi","",30).contains("嗲声嗲气"),label+" diashengdiaqi "+e.candidates("diashengdiaqi","",5));
  // habit: repeatedly pick 高 (gao) -> default for 426 flips to gao
  Engine e2=new Engine();e2.load(new FileInputStream(a[0]));
  e2.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
  for(int i=0;i<30;i++)e2.learn("高");
  List<String> col2=e2.syllableColumnOptions(new String[]{"gao"},0,true,"");
  System.out.println(label+" habit col="+col2.subList(0,Math.min(5,col2.size()))+" py426="+e2.bestPy9("426","")+" first="+e2.candidates9("426","",5));
  check(e2.bestPy9("426","").equals("gao"),label+" habit flips 426 default to gao");
  check(!col2.isEmpty()&&col2.get(0).equals("gao"),label+" habit left col first=gao");
  // context: 你好 -- prev 你, code 426 -> hao stays
  check(e.bestPy9("426","你").equals("hao"),label+" context 你+426=hao got "+e.bestPy9("426","你"));
  // whole-sentence: FIRST character by context/habit/common
  String[][] sent={
   {"9694264244326","我"},{"6442662","你"},{"5468426842674436426","今"},
   {"96636947478","我"},{"8274496337364968","他"},{"646484265426","明"},
   {"94394364","谢"},{"9694432653","我"},{"42633","好"},{"8263636852453","他"}};
  for(String[] sc:sent){
    List<String> cc=e.candidates9(sc[0],"",30);
    check(!cc.isEmpty()&&cc.get(0).startsWith(sc[1]),
      label+" sentence "+sc[0]+" first char="+sc[1]+" got "+(cc.isEmpty()?"":cc.get(0)));
  }
  check(e.candidates9("8274496337364968","",30).get(0).startsWith("他是"),
    label+" 他是我的朋友 not 他试 got "+e.candidates9("8274496337364968","",30).get(0));
  // habit sentence first char: learned 高兴 leads its sentence code
  check(e2.candidates9("4269464","",30).get(0).startsWith("高"),
    label+" habit sentence first=高 got "+e2.candidates9("4269464","",30).get(0));
  // context prev flips first char: 我+94264 -> 想 (xiang), not 长/向
  check(e.candidates9("94264","我",30).get(0).equals("想"),
    label+" context 我+94264=想 got "+e.candidates9("94264","我",30).get(0));
  System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
  if(fail>0)System.exit(1);
 }
}
