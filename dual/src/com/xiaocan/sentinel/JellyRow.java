package com.xiaocan.sentinel.dual;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.util.AttributeSet;
import android.view.View;
import android.widget.*;
public class JellyRow extends LinearLayout {
    private final android.graphics.drawable.Drawable pill;
    private ValueAnimator anim;
    private float x=-1,stretch;
    private int selected=-1;
    public JellyRow(Context c,AttributeSet a){super(c,a);pill=c.getDrawable(R.drawable.bg_rate).mutate();}
    void select(int k){
        if(k==selected)return;
        if(anim!=null)anim.cancel();
        selected=k;
        if(k>=3||x==-1||!isLaidOut()){x=k>=3?-1:k;stretch=0;invalidate();return;}
        float from=x, initial=stretch;
        anim=ValueAnimator.ofFloat(0,1);
        anim.setDuration(340);
        anim.setInterpolator(null);
        anim.addUpdateListener(a->{
            float t=a.getAnimatedFraction(),u=1-t;
            x=from+(k-from)*(1+u*u*(1.95f*t-1));
            stretch=initial*u*u+Math.min(1,Math.abs(k-from))*(float)Math.sin(2*Math.PI*t)*u*.31f;
            if(t==1){x=k;stretch=0;}
            invalidate();
        });
        anim.start();
    }
    @Override protected void dispatchDraw(Canvas c){
        View v=getChildAt(0);
        float step=getChildAt(1).getLeft()-v.getLeft();
        for(int i=0;i<3;i++){
            TextView b=(TextView)getChildAt(i);
            int color=selected<3&&selected>=0&&Math.abs(x-i)<.49f?Color.WHITE:0xff446482;
            if(b.getCurrentTextColor()!=color)b.setTextColor(color);
        }
        if(selected>=0 && selected<3){
            View b=getChildAt(Math.max(0,Math.min(2,Math.round(x))));
            float mid=b.getLeft()+b.getWidth()/2f+(x-Math.round(x))*step;
            float w=b.getWidth()*(.5f+stretch),h=b.getHeight()*(.5f-stretch*.36f);
            float y=(b.getTop()+b.getBottom())/2f;
            pill.setBounds(Math.round(mid-w),Math.round(y-h),Math.round(mid+w),Math.round(y+h));
            pill.draw(c);
        }
        super.dispatchDraw(c);
    }
}
