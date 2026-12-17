import com.zwx.ime.Skin;
public class SkinTest{
    static double lum(int c){
        double[] v=new double[3];
        for(int i=0;i<3;i++){double x=((c>>(16-8*i))&0xFF)/255.0;
            v[i]=x<=0.03928?x/12.92:Math.pow((x+0.055)/1.055,2.4);}
        return 0.2126*v[0]+0.7152*v[1]+0.0722*v[2];
    }
    static double ratio(int a,int b){
        double x=lum(a),y=lum(b);
        return (Math.max(x,y)+0.05)/(Math.min(x,y)+0.05);
    }
    public static void main(String[] a){
        int fails=0;
        // default follows theme, unchanged palettes
        if(Skin.resolve(0,false)!=Skin.LIGHT){System.out.println("FAIL default light");fails++;}
        if(Skin.resolve(0,true)!=Skin.DARK){System.out.println("FAIL default dark");fails++;}
        if(Skin.NAMES.length!=Skin.SKINS.length+1){System.out.println("FAIL names");fails++;}
        for(int i=0;i<Skin.SKINS.length;i++){
            Skin s=Skin.SKINS[i];
            if(Skin.resolve(i+1,true)!=s||Skin.resolve(i+1,false)!=s){
                System.out.println("FAIL resolve "+s.name);fails++;}
            double fgKey=ratio(s.fg,s.key), fgBg=ratio(s.fg,s.bg),
                   first=ratio(s.firstCandFg,s.firstCandBg), acc=ratio(0xFFFFFFFF,s.accent);
            System.out.printf("%s fg/key=%.2f fg/bg=%.2f first=%.2f white/accent=%.2f%n",
                s.name,fgKey,fgBg,first,acc);
            if(fgKey<4.5||fgBg<4.5||first<3.0||acc<2.5){
                System.out.println("FAIL contrast "+s.name);fails++;}
        }
        if(Skin.resolve(99,false)!=Skin.LIGHT){System.out.println("FAIL invalid id");fails++;}
        System.out.println(fails==0?"ALL PASS":"FAILURES="+fails);
        if(fails>0)System.exit(1);
    }
}
