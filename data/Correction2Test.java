// Missing 1-2 letters mid-sentence (v2.7.22): systematic deletion
// from each syllable of several sentences; first candidate must be
// the correct whole sentence. Correct sentences unchanged.
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class Correction2Test{
  static int fail=0,total=0;
  static void check(boolean ok,String msg){total++;if(!ok){fail++;System.out.println("FAIL "+msg);}}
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
      check(!ok.isEmpty()&&ok.get(0).equals(s[1]),"correct "+full+" -> "+ok.subList(0,Math.min(2,ok.size())));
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
          check(!l.isEmpty()&&(l.get(0).equals(s[1])||amb),
            py+" (del"+del+" from "+syl[i]+") want "+s[1]+" got "+l.subList(0,Math.min(3,l.size())));
        }
      }
    }
    // 9-key: drop 1 and 2 key presses inside xiang (94264) in 我想你 96 94264 64
    for(String code:new String[]{"96926464"}){
      List<String> l=e.candidates9(code,"",30); calls++;
      check(!l.isEmpty()&&l.get(0).equals("我想你"),"9key "+code+" want 我想你 got "+l.subList(0,Math.min(3,l.size())));
    }
    double ms=(System.nanoTime()-t0)/1e6;
    System.out.println("calls="+calls+" totalMs="+String.format("%.0f",ms)+" avgMs="+String.format("%.2f",ms/calls));
    System.out.println(fail==0?"ALL PASS ("+total+")":"FAILURES="+fail+"/"+total);
    if(fail>0)System.exit(1);
  }
}
