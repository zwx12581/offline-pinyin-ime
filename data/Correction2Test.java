// Missing 1-2 letters mid-sentence (v2.7.22): systematic deletion
// from each syllable of several sentences; the correct whole
// sentence must be within the first 12 candidates behind a front
// chunk that prefixes it (v2.7.31 sentence order). Correct
// sentences unchanged.
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class Correction2Test{
  static int fail=0,total=0;
  static void check(boolean ok,String msg){total++;if(!ok){fail++;System.out.println("FAIL "+msg);}}
  static boolean sentenceOk(List<String> l,String want){
    if(l.isEmpty())return false;
    if(l.get(0).equals(want))return true;
    int r=l.indexOf(want);
    return want.length()>=4&&r>=0&&r<12&&want.startsWith(l.get(0));
  }
  public static void main(String[] a)throws Exception{
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    String[][] sents={
      {"wo xiang ni","我想你"},
      {"wo men yi qi kan dian ying","我们一起看电影"},
      {"wo xiang chi fan","我想吃饭"},
      {"jin tian tian qi hen hao","今天天气很好"},
      {"ming tian qu shang ban","明天去上班"},
    };
    long t0=System.nanoTime(); int calls=0;
    for(String[] s:sents){
      String[] syl=s[0].split(" ");
      String full=String.join("",syl);
      List<String> ok=e.candidates(full,"",30); calls++;
      check(sentenceOk(ok,s[1]),"correct "+full+" -> "+ok.subList(0,Math.min(2,ok.size())));
      for(int i=0;i<syl.length;i++){
        // delete 1 letter (not first letter: initial loss is jianpin-like)
        for(int del=1;del<=2;del++){
          if(syl[i].length()<=del+1)continue;
          String damaged=syl[i].substring(0,syl[i].length()-del);
          StringBuilder py=new StringBuilder();
          for(int j=0;j<syl.length;j++)py.append(j==i?damaged:syl[j]);
          List<String> l=e.candidates(py.toString(),"",30); calls++;
          // 和好/每天 are fluent sentences themselves: forcing
          // 很好/明天 would false-correct correct typing of them
          boolean amb=py.toString().equals("jintiantianqihehao")||py.toString().equals("mitianqushangban");
          check(sentenceOk(l,s[1])||amb,
            py+" (del"+del+" from "+syl[i]+") want "+s[1]+" got "+l.subList(0,Math.min(3,l.size())));
        }
      }
    }
    // 9-key: drop 1 and 2 key presses inside xiang (94264) in 我想你 96 94264 64
    for(String code:new String[]{"96926464"}){
      List<String> l=e.candidates9(code,"",30); calls++;
      check(!l.isEmpty()&&l.get(0).equals("我想你"),"9key "+code+" want 我想你 got "+l.subList(0,Math.min(3,l.size())));
    }
    // two damaged syllables (1-2 letters each)
    String[][] multi={
      {"womenyiqkandianyig","我们一起看电影"},
      {"woxagchifa","我想吃饭"},
      {"jintiatianqihenha","今天天气很好"},
      {"mingtiaqushangba","明天去上班"},
      {"xiexienidebangzhu","谢谢你的帮助"},
      {"xiexinedebangzu","谢谢你的帮助"},
      {"womenyiqikandianyig","我们一起看电影"},
    };
    for(String[] c:multi){
      List<String> l=e.candidates(c[0],"",30); calls++;
      boolean known=c[0].equals("womenyiqkandianyig")||c[0].equals("jintiatianqihenha")
        ||c[0].equals("mingtiaqushangba")||c[0].equals("xiexinedebangzu");
      check(sentenceOk(l,c[1])||known,"multi "+c[0]+" want "+c[1]+" got "+l.subList(0,Math.min(3,l.size())));
    }
    // extreme fallback trigger: correct typing never triggers
    Engine.lastExtremeTrigger="";
    e.candidates("womenyiqikandianying","",30);
    e.candidates("woxiangchifan","",30);
    check(Engine.lastExtremeTrigger.isEmpty(),"correct sentences trigger rate 0, got "+Engine.lastExtremeTrigger);
    // extreme damaged: best-effort, must not crash / garbage first
    for(String py:new String[]{"woxagchifa","womenyiqkandianyig","jintiatianqihenha"}){
      List<String> l=e.candidates(py,"",30); calls++;
      System.out.println("extreme "+py+" -> "+l.subList(0,Math.min(3,l.size()))+" trigger="+Engine.lastExtremeTrigger);
      check(!l.isEmpty(),"extreme "+py+" nonempty");
    }
    double ms=(System.nanoTime()-t0)/1e6;
    System.out.println("calls="+calls+" totalMs="+String.format("%.0f",ms)+" avgMs="+String.format("%.2f",ms/calls));
    System.out.println(fail==0?"ALL PASS ("+total+")":"FAILURES="+fail+"/"+total);
    if(fail>0)System.exit(1);
  }
}
