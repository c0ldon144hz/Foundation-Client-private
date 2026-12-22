package dev.foundation.game;

import java.util.HashMap;

/**
 * One place for every animation: durations, easing curves, the global speed and reduced motion. Animations are
 * timed with {@link System#nanoTime()}, so they take the same time at any frame rate.
 */
final class Motion {
    static final int MENU_OPEN=250, MENU_CLOSE=180, HOVER=120, TOGGLE=180, EXPAND=220, DROPDOWN=160,
        NOTE_IN=250, NOTE_OUT=200, THEME=350, PRESS=90, SLIDER=110, SCROLL=180, STAGGER=35, MOVE=200;
    /** Global multiplier from the theme: 2 runs everything twice as fast. */
    static float speed=1;
    /** Reduced motion: transitions finish at once, nothing slides or scales. */
    static boolean reduced;

    /** How long an animation of {@code ms} milliseconds takes right now, in seconds. */
    static float seconds(int ms) { return reduced ? 1e-4f : ms/1000f/Math.max(.05f,speed); }
    /** Progress from 0 to 1 of an animation that started at {@code start}. */
    static float progress(long start,int ms) {
        return Math.clamp((System.nanoTime()-start)/1e9f/seconds(ms),0f,1f);
    }
    static float easeOutCubic(float t) { t=Math.clamp(t,0,1); float u=1-t; return 1-u*u*u; }
    static float easeInCubic(float t) { t=Math.clamp(t,0,1); return t*t*t; }
    static float easeOutQuint(float t) { t=Math.clamp(t,0,1); float u=1-t; return 1-u*u*u*u*u; }
    static float easeInOutQuint(float t) {
        t=Math.clamp(t,0,1);
        return t<.5f ? 16*t*t*t*t*t : 1-(float)Math.pow(-2*t+2,5)/2;
    }
    /** Slide distance, which reduced motion turns into none. */
    static float slide(float pixels) { return reduced ? 0 : pixels; }

    enum Ease { OUT_CUBIC, IN_OUT_QUINT, OUT_QUINT }
    static float ease(Ease e,float t) {
        return switch (e) { case OUT_CUBIC -> easeOutCubic(t); case IN_OUT_QUINT -> easeInOutQuint(t); case OUT_QUINT -> easeOutQuint(t); };
    }

    /**
     * Named values that move toward a target over a fixed time. Changing the target starts a new transition from
     * wherever the value is, so interrupted animations never jump.
     */
    static final class Tweens {
        private static final class State { float from, to, value; long start; int ms; Ease ease; }
        private final HashMap<String,State> values=new HashMap<>(256);

        float to(String key,float target,int ms) { return to(key,target,ms,Ease.OUT_CUBIC,target); }
        float to(String key,float target,int ms,float initial) { return to(key,target,ms,Ease.OUT_CUBIC,initial); }
        float to(String key,float target,int ms,Ease ease,float initial) {
            var s=values.get(key);
            long now=System.nanoTime();
            if (s==null) {
                if (values.size()>4096) values.clear();
                s=new State();
                s.from=s.to=s.value=initial;
                s.start=now; s.ms=ms; s.ease=ease;
                values.put(key,s);
            }
            if (s.to!=target) { s.from=s.value; s.to=target; s.start=now; s.ms=ms; s.ease=ease; }
            if (s.value==s.to) return s.value;
            float t=Math.clamp((now-s.start)/1e9f/seconds(s.ms),0f,1f);
            s.value=t>=1 ? s.to : s.from+(s.to-s.from)*ease(s.ease,t);
            return s.value;
        }
        /** Jump straight to a value. */
        void set(String key,float value) {
            var s=values.computeIfAbsent(key,k->new State());
            s.from=s.to=s.value=value; s.start=System.nanoTime(); s.ms=1; s.ease=Ease.OUT_CUBIC;
        }
        float get(String key,float fallback) { var s=values.get(key); return s==null ? fallback : s.value; }
    }
}
