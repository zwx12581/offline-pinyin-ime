import com.zwx.ime.PickedSegments;
public class PickedSegmentsTest{
    static int fail=0;
    static void eq(Object got,Object want,String name){
        if(!String.valueOf(got).equals(String.valueOf(want))){
            System.out.println("FAIL "+name+" got="+got+" want="+want);fail++;
        }else System.out.println("ok "+name+"="+got);
    }
    public static void main(String[] a){
        // whole sentence typed, picked front-to-back one by one:
        // wo'xiang'yao'chi'fan -> 我 | 想要 | (chi'fan still composing)
        PickedSegments p=new PickedSegments();
        eq(p.isEmpty(),true,"emptyAtStart");
        p.push("我","wo",1);
        p.push("想要","xiangyao",2);
        eq(p.size(),2,"twoSegs");
        eq(p.allText(),"我想要","allText");
        eq(p.texts().toString(),"[我, 想要]","texts");
        // tap the just-picked dark block （想要）: only it reverts
        String[] plan=p.planRevert(1);
        eq(plan[0],"想要","revertLastText");
        eq(plan[1],"xiangyao","revertLastCode");
        eq(p.sylCountFrom(1),2,"revertLastSyl");
        eq(p.size(),2,"planDoesNotMutate");
        p.truncate(1);
        eq(p.allText(),"我","afterTruncate");
        // re-pick differently, then tap the FIRST segment: it and
        // everything picked after it revert together
        p.push("想","xiang",1);
        String[] plan0=p.planRevert(0);
        eq(plan0[0],"我想","revertFromFirstText");
        eq(plan0[1],"woxiang","revertFromFirstCode");
        eq(p.sylCountFrom(0),2,"revertFromFirstSyl");
        p.truncate(0);
        eq(p.isEmpty(),true,"emptyAfterRevertAll");
        // invalid taps are no-ops
        eq(p.planRevert(0),null,"revertEmptyNull");
        p.push("好","hao",1);
        eq(p.planRevert(5),null,"revertOutOfRangeNull");
        eq(p.planRevert(-1),null,"revertNegativeNull");
        eq(p.size(),1,"invalidRevertKeepsSegs");
        // junk pushes ignored
        p.push("","x",1);p.push("x","",1);p.push(null,null,0);
        eq(p.size(),1,"junkPushIgnored");
        // 9-key digit codes restore verbatim
        PickedSegments n=new PickedSegments();
        n.push("好的","42633",2);
        eq(n.planRevert(0)[1],"42633","nineCodeRestored");
        n.clear();
        eq(n.isEmpty(),true,"clear");
        // ---- held model (v2.7.32): dropdown/bar picks replace
        // pinyin in the line, nothing commits until all picked.
        // Simulate service flow: composing + held segments.
        PickedSegments h=new PickedSegments();
        String composing="tashiwodepengyou";
        String committed=""; // input box stays empty while held
        // pick 他是 (consumed 5) from dropdown
        h.push("他是",composing.substring(0,5),2);
        composing=composing.substring(5);
        eq(committed,"","heldNotInBox1");
        eq(h.allText(),"他是","heldLine1");
        eq(composing,"wodepengyou","restComposing1");
        // close dropdown, second filter in candidate bar: pick 我的
        h.push("我的",composing.substring(0,4),2);
        composing=composing.substring(4);
        eq(committed,"","heldNotInBox2");
        eq(h.texts().toString(),"[他是, 我的]","heldDarkBlocks");
        // tap wrong segment 我的: back to pinyin, re-pick 我得
        String[] rp=h.planRevert(1);
        composing=rp[1]+composing;h.truncate(1);
        eq(composing,"wodepengyou","revertRestoresPinyin");
        eq(h.allText(),"他是","revertKeepsEarlier");
        h.push("我得",composing.substring(0,4),2);
        composing=composing.substring(4);
        // final pick 朋友: whole sentence commits at once
        committed=h.allText()+"朋友";h.clear();composing="";
        eq(committed,"他是我得朋友","finalCommitWhole");
        eq(h.isEmpty(),true,"heldClearedAfterFinal");
        // delete stranded: remainder deleted, last held reverts
        PickedSegments d=new PickedSegments();
        d.push("我今天","wojintian",3);
        String[] dp=d.planRevert(d.size()-1);
        eq(dp[1],"wojintian","strandedRevertCode");
        System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
        if(fail>0)System.exit(1);
    }
}
