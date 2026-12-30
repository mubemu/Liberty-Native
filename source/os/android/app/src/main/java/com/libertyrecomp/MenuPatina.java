package com.libertyrecomp;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;

/** Button chrome only. Non-interactive city artwork, status labels and telemetry keep their colors. */
final class MenuPatina {
    static final int BASE=0xff8c9c89, TAB=0xff2d3c30;
    private static final int INK=0xff111612, LIGHT_RING=0xffd3e3ce, DARK_RING=0xff283a30;
    private MenuPatina() {}

    static ColorStateList radio() {
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{android.R.attr.state_checked},{}},
                new int[]{0xff728078,BASE,0xffb4bfb5});
    }

    private static GradientDrawable rounded(int fill,int radius) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(radius);
        return d;
    }

    static StateListDrawable background(int fill,int radius,int focusWidth,int pressWidth) {
        boolean patina=fill==BASE;
        GradientDrawable normal=rounded(fill,radius);
        GradientDrawable focus=rounded(fill,radius);
        focus.setStroke(focusWidth,patina?DARK_RING:LIGHT_RING);
        GradientDrawable press=rounded(patina?0xffb6c9af:(fill==Color.TRANSPARENT?0x24c0d5c9:fill),radius);
        press.setStroke(pressWidth,patina?0xff16241b:0xffe6efe9);
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},normal);
        states.addState(new int[]{android.R.attr.state_pressed},press);
        states.addState(new int[]{android.R.attr.state_focused},focus);
        states.addState(new int[]{},normal);
        return states;
    }

    static void quickButton(Button button) {
        // Keep platform dialog button size, padding, hitbox and click/focus behavior; replace only its paint.
        Drawable old=button.getBackground();
        int minW=Math.max(button.getMinimumWidth(),old==null?0:old.getMinimumWidth());
        int minH=Math.max(button.getMinimumHeight(),old==null?0:old.getMinimumHeight());
        int start=button.getPaddingStart(),top=button.getPaddingTop();
        int end=button.getPaddingEnd(),bottom=button.getPaddingBottom();
        float dp=button.getResources().getDisplayMetrics().density;
        button.setBackgroundTintList(null);
        button.setBackground(background(BASE,Math.round(8*dp),Math.round(2*dp),Math.round(3*dp)));
        button.setMinimumWidth(minW); button.setMinimumHeight(minH);
        button.setPaddingRelative(start,top,end,bottom);
        button.setTextColor(INK);
    }
}
