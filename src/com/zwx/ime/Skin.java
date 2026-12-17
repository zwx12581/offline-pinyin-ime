package com.zwx.ime;

/** Selectable keyboard skins (v2.7.20). Original generic color
 *  schemes only — no third-party brand skins/assets.
 *  id 0 = 跟随系统 (existing light/dark palettes, default so
 *  existing users see no change); ids 1..6 are fixed skins that
 *  override the light/dark choice while selected. */
public class Skin{
    public final String name;
    public final boolean dark;
    public final int bg,key,func,fg,muted,accent,accentSoft,pressed,
        divider,panel,panelStroke,chip,leftBg,subFg,firstCandBg,firstCandFg;
    private Skin(String name,boolean dark,int bg,int key,int func,int fg,int muted,
            int accent,int accentSoft,int pressed,int divider,int panel,int panelStroke,
            int chip,int leftBg,int subFg,int firstCandBg,int firstCandFg){
        this.name=name;this.dark=dark;this.bg=bg;this.key=key;this.func=func;
        this.fg=fg;this.muted=muted;this.accent=accent;this.accentSoft=accentSoft;
        this.pressed=pressed;this.divider=divider;this.panel=panel;
        this.panelStroke=panelStroke;this.chip=chip;this.leftBg=leftBg;
        this.subFg=subFg;this.firstCandBg=firstCandBg;this.firstCandFg=firstCandFg;
    }
    // existing palettes, unchanged (default 跟随系统)
    public static final Skin LIGHT=new Skin("经典白",false,
        0xFFECEEF3,0xFFFFFFFF,0xFFD9DDE6,0xFF22242A,0xFF9AA0AE,
        0xFF3B7DFF,0xFFDCE8FF,0xFFC9D6F5,0xFFC6CBD8,0xFFFFFFFF,0xFFD8DBE3,
        0xFFF0F1F6,0xFFE4E7EF,0xFF444854,0xFFDCE8FF,0xFF1D4ED8);
    public static final Skin DARK=new Skin("深色",true,
        0xFF17181C,0xFF34373F,0xFF26282F,0xFFF2F3F5,0xFF7C8089,
        0xFF3B7DFF,0xFF2E3A55,0xFF4A4E5A,0xFF3A3D46,0xFF23242B,0xFF3A3B44,
        0xFF2E2F38,0xFF1E1F26,0xFFC9CDD6,0xFF34373F,0xFFF2F3F5);
    /** Fixed skins, index = skinId-1. */
    public static final Skin[] SKINS={
        // 1 经典白 — clean light (same family as default light)
        LIGHT,
        // 2 深空黑 — OLED true-black-ish
        new Skin("深空黑",true,
            0xFF000000,0xFF1C1C1E,0xFF111113,0xFFF5F5F7,0xFF8E8E93,
            0xFF0A84FF,0xFF0B2A4A,0xFF2C2C2E,0xFF2A2A2C,0xFF0D0D0F,0xFF2A2A2C,
            0xFF1C1C1E,0xFF0A0A0B,0xFFD1D1D6,0xFF1C1C1E,0xFFF5F5F7),
        // 3 护眼米 — warm beige eye-care
        new Skin("护眼米",false,
            0xFFF3EAD8,0xFFFFFBF0,0xFFE7DCC3,0xFF4A3F2A,0xFFA89878,
            0xFFB7791F,0xFFF0DFBB,0xFFE8D3A8,0xFFD8C8A4,0xFFFFFBF0,0xFFE0D2B2,
            0xFFF7EFDB,0xFFEBDFC6,0xFF6B5B3E,0xFFF0DFBB,0xFF8A5A12),
        // 4 清新蓝 — fresh blue
        new Skin("清新蓝",false,
            0xFFDFECFB,0xFFFFFFFF,0xFFC4DCF7,0xFF173A5E,0xFF7FA3C4,
            0xFF1D7FE0,0xFFC9E2FB,0xFFA9D0F5,0xFFA9C8E8,0xFFFFFFFF,0xFFB9D4F2,
            0xFFEAF3FE,0xFFCFE4FA,0xFF2E5A86,0xFFC9E2FB,0xFF0B5CAD),
        // 5 少女粉 — soft pink
        new Skin("少女粉",false,
            0xFFFDE7EF,0xFFFFFFFF,0xFFF8CFE0,0xFF5E2438,0xFFC48CA3,
            0xFFE7548C,0xFFFBD3E2,0xFFF6B8D0,0xFFF0B9CE,0xFFFFFFFF,0xFFF3C6D8,
            0xFFFFF0F5,0xFFFADCE8,0xFF8A4460,0xFFFBD3E2,0xFFC22A63),
        // 6 石墨灰 — graphite professional dark
        new Skin("石墨灰",true,
            0xFF23262B,0xFF3A3E46,0xFF2B2F36,0xFFECEEF1,0xFF9AA1AD,
            0xFF9A7B3F,0xFF3D3A2E,0xFF4C515B,0xFF454B55,0xFF2B2F36,0xFF454B55,
            0xFF343941,0xFF262A30,0xFFD4D9E0,0xFF3A3E46,0xFFF3E3BC),
    };
    public static final String[] NAMES={"跟随系统（深/浅色）","经典白","深空黑","护眼米","清新蓝","少女粉","石墨灰"};
    /** Resolve palette: skinId 0 follows light/dark theme. */
    public static Skin resolve(int skinId,boolean systemDark){
        if(skinId>=1&&skinId<=SKINS.length)return SKINS[skinId-1];
        return systemDark?DARK:LIGHT;
    }
}
