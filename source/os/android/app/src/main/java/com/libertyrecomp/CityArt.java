package com.libertyrecomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** Static, resolution-independent launcher illustration. No animation or game resources. */
final class CityArt extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path span = new Path();
    private final LinearGradient sky = new LinearGradient(0, 0, 0, 230,
            new int[]{0xff121714, 0xff35463c, 0xff8c9c89, 0xffd1cebb},
            new float[]{0, .39f, .73f, 1}, Shader.TileMode.CLAMP);
    private final LinearGradient shade = new LinearGradient(0, 190, 0, 258,
            0x00121714, 0xff121714, Shader.TileMode.CLAMP);
    private int seed;
    CityArt(Context context) { super(context); }

    private int rand(int bound) {
        seed = seed * 1664525 + 1013904223;
        return (seed >>> 12) % bound;
    }

    private void rect(Canvas c, float x, float y, float w, float h, int color) {
        p.setColor(color);
        c.drawRect(x, y, x+w, y+h, p);
    }

    private void skyline(Canvas c, int base, int shade, int max, int step) {
        for (int x = -4; x < 330;) {
            int w = 6 + rand(14);
            int y = base - 7 - rand(max);
            rect(c, x, y, w, 238-y, shade);
            rect(c, x+2, y-3, w/2, 4, shade);
            if (rand(4) == 0) rect(c, x+3, y-10, .65f, 9, shade);
            for (int i=x+2; i < x+w-1; i+=step)
                for (int j=y+3; j < 213; j+=4)
                    if (rand(7)==0) rect(c, i, j, 1.35f, .85f, 0x80bdcba8);
            x += w+rand(3);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (getWidth()==0 || getHeight()==0) return;
        seed=42;
        c.save();
        c.scale(getWidth()/320f, getHeight()/260f);
        p.setShader(sky);
        c.drawRect(0,0,320,260,p);
        p.setShader(null);
        p.setColor(0xffe1e5e0);
        c.save();
        c.translate(241,113);
        c.scale(1,260f*getWidth()/(320f*getHeight()));
        c.drawCircle(0,0,33,p);
        c.restore();
        for (int i=0;i<33;i++) rect(c,rand(320), 98+rand(65), 18+rand(84), .5f+rand(3), 0x179bb0ac);
        skyline(c,191,0xff64776a,42,4);
        skyline(c,203,0xff3b5044,62,4);
        int ink=0xff203129;
        rect(c,215,134,23,77,ink);
        rect(c,219,122,15,14,ink);
        rect(c,222,114,9,10,ink);
        rect(c,224,109,5,7,ink);
        rect(c,226,89,1,21,ink);
        rect(c,225.7f,88,1.6f,1.6f,0xffff937f);
        for (int i=0;i<5;i++) rect(c,218+4*i,137,1,55,0xff556867);
        skyline(c,220,0xff1b2921,56,5);
        // Stepped bridge piers, suspension cable and vertical hangers.
        int bridge=0xff101711;
        for (int x : new int[]{41,157}) {
            rect(c,x-4,119,8,112,bridge);
            rect(c,x-6,173,12,58,bridge);
            rect(c,x-5,123,10,3,bridge);
            rect(c,x-1,124,1,53,0xff5d726e);
            rect(c,x-1,116,2,2,0xfffca18c);
        }
        p.setColor(bridge);
        p.setStrokeWidth(.65f);
        for (int x=0;x<320;x+=5) {
            float t = x<157 ? (x-99)/58f : (x-235)/78f;
            float y = 164-43*Math.min(t*t,1);
            if (x<41) y=121+(41-x)*.86f;
            c.drawLine(x,y,x,185,p);
        }
        span.reset();
        span.moveTo(-5,160);
        span.lineTo(41,121);
        span.quadTo(99,207,157,121);
        span.quadTo(235,207,313,121);
        span.lineTo(325,130);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        c.drawPath(span,p);
        p.setStyle(Paint.Style.FILL);
        rect(c,309,120,8,104,bridge);
        rect(c,0,184,320,7,bridge);
        for (int x=0;x<320;x+=19) rect(c,x,183,2,.9f,0xffe0caa8);
        rect(c,0,213,320,47,0xff151f19);
        for (int i=0;i<110;i++) rect(c,rand(320),213+rand(25),rand(11)+2,.7f,0x4896ab91);
        p.setShader(shade);
        p.setColor(0xffffffff);
        c.drawRect(0,190,320,260,p);
        p.setShader(null);
        c.restore();
    }
}
