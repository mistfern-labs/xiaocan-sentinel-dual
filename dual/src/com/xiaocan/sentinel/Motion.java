package com.xiaocan.sentinel.dual;
import android.animation.*;
import android.view.*;
import android.view.animation.*;
import android.os.Build;
import android.graphics.*;
final class Motion {
    final View list;
    ValueAnimator active;
    float blur;
    Motion(View list){this.list=list;}
    static int[] origin(View source) {
        int[] point = new int[2];
        source.getLocationOnScreen(point);
        point[0] += source.getWidth() / 2;
        point[1] += source.getHeight() / 2;
        return point;
    }

    static void expand(View panel, int[] source) {
        if (source == null || !ValueAnimator.areAnimatorsEnabled()) return;
        panel.setAlpha(0);
        panel.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            public boolean onPreDraw() {
                panel.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] where = new int[2];
                panel.getLocationOnScreen(where);
                panel.setPivotX(source[0] - where[0]);
                panel.setPivotY(source[1] - where[1]);
                panel.setScaleX(.28f);
                panel.setScaleY(.28f);
                panel.animate().alpha(1).scaleX(1).scaleY(1).setDuration(310)
                        .setInterpolator(new PathInterpolator(.18f,.8f,.2f,1)).start();
                return true;
            }
        });
    }

    static void collapse(View panel, Runnable done) {
        if (!panel.isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
            done.run();
            return;
        }
        panel.animate().cancel();
        panel.animate().alpha(0).scaleX(.28f).scaleY(.28f).setDuration(215)
                .setInterpolator(new PathInterpolator(.45f,0,.8f,.4f)).withEndAction(done).start();
    }

    static void press(View v){
        v.setOnTouchListener((view,e)->{
            int a=e.getActionMasked();
            if(a==0||a==1||a==3){
                float f=a==0?.955f:1f;
                view.animate().scaleX(f).scaleY(f).setDuration(a==0?85:185)
                     .setInterpolator(a==0?new DecelerateInterpolator():new OvershootInterpolator(1.1f)).start();
            }
            return false;
        });
    }
    void effect(float amount){
        if(Build.VERSION.SDK_INT>=31 && list.isHardwareAccelerated()){
            blur=amount;
            list.setRenderEffect(amount<.55f?null:RenderEffect.createBlurEffect(amount,amount,Shader.TileMode.CLAMP));
        }
    }
    void stop(){
        if(active!=null){active.cancel();active=null;}
        effect(0);list.setTranslationY(0);list.setAlpha(1);
    }
    void reveal(){
        boolean resume=active!=null&&active.isRunning();
        if(active!=null)active.cancel();
        if(!ValueAnimator.areAnimatorsEnabled()||list.getVisibility()!=View.VISIBLE){stop();return;}
        float d=list.getResources().getDisplayMetrics().density;
        float y=resume?list.getTranslationY():10*d, a=resume?list.getAlpha():.64f, b=resume?blur:3*d;
        active=ValueAnimator.ofFloat(0,1);active.setDuration(265);
        active.setInterpolator(new PathInterpolator(.22f,.78f,.28f,1));
        active.addUpdateListener(v->{
            float t=(float)v.getAnimatedValue(),u=1-t;
            list.setTranslationY(y*u);list.setAlpha(a+(1-a)*t);effect(b*u*u);
        });
        active.start();
    }
}
