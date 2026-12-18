// Fixed-geometry test (v2.7.24): key rects identical idle vs typing.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/KeyboardGeometry.java data/GeometryTest.java
//   java -cp /tmp/ptest GeometryTest
import com.zwx.ime.*;
public class GeometryTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
  public static void main(String[] a){
    float[] scales={0.85f,1f,1.2f,1.4f};
    float dens=2.75f, W=1080f;
    for(float s:scales){
      // total height as onMeasure: (kh*4+16dp+56dp)*scale, kh=W*0.122
      float H=(W*0.122f*4+16*dens+56*dens)*s;
      boolean same=true; StringBuilder sb=new StringBuilder();
      for(int r=0;r<4;r++){
        float idleTop=KeyboardGeometry.keyRowTopPx(r,H,s,dens);
        float typTop=KeyboardGeometry.keysTopDp(s,true)*dens+6*dens
          +r*KeyboardGeometry.keyRowHeightPx(H,s,dens);
        float kh=KeyboardGeometry.keyRowHeightPx(H,s,dens);
        if(idleTop!=typTop)same=false;
        sb.append(String.format(" r%d top=%.1f h=%.1f",r,idleTop,kh));
      }
      check(same,"scale "+s+" all 4 key rows identical idle/typing:"+sb);
      check(KeyboardGeometry.keysTopDp(s,false)==KeyboardGeometry.keysTopDp(s,true),
        "scale "+s+" keysTop="+KeyboardGeometry.keysTopDp(s,false)+"dp both states");
      float idleCy=KeyboardGeometry.candRowTopDp(s,false), typCy=KeyboardGeometry.candRowTopDp(s,true);
      check(idleCy==10*s&&typCy==20*s&&Math.abs(idleCy+36*s-46*s)<0.01f&&Math.abs(typCy+36*s-56*s)<0.01f,
        "scale "+s+" strip: idle row centred "+idleCy+".."+(idleCy+36*s)+", typing "+typCy+".."+(56*s)+", strip fixed "+(56*s));
    }
    // 9-key and 26-key share keysTop/keyRowHeight formulas (build() uses
    // dp(keysTopDp())+dp(6)+r*kh for every mode) -> covered above.
    System.out.println(fail==0?"ALL PASS":"FAILURES "+fail);
    if(fail>0)System.exit(1);
  }
}
