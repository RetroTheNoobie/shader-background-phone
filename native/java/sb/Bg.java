package sb;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.opengl.*;
import android.os.*;
import android.view.*;
import android.view.inspector.WindowInspector;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;

/**
 * Draws the theme's shader behind Discord's own views.
 *
 * The picture is a layer of its own (a SurfaceView) that Android puts under Discord's window, so a new frame never makes
 * Discord draw again. It is drawn small and stretched, in short strips, inside a fixed share of the graphics chip's time.
 */
public final class Bg implements SurfaceHolder.Callback, Application.ActivityLifecycleCallbacks, Runnable {
  /** Null while nothing changed since `have`. Else: generation, main code, state code or "", then the uniform names of buffer and picture for main and for state. */
  static native String[] program(int have);
  static native int[] pictureSize();
  static native void picture(ByteBuffer into);
  static native void uniforms(ByteBuffer into, float w, float h, float x, float y, float t, float scale, float focused, float down, float frame);
  /** Levels as Sunbird's, and 9 for how far the drawing got. */
  static native void log(int level, String text);
  /** Whether the theme has a shader and it may be drawn. */
  static native boolean wanted();
  /** Notes on disk that the shader is on screen, so a crash while it is keeps it off the next time. */
  static native void mark(boolean drawing);

  static Bg one; static final Handler MAIN = new Handler(Looper.getMainLooper());
  static final int UNIFORM_BYTES = 1024;
  /** Milliseconds of the graphics chip a frame may take, of the 33 there are. The rest is Discord's. */
  static final float BUDGET = 7;
  /** Milliseconds one uninterrupted piece of drawing may take, so Discord never waits longer than that. */
  static final float STRIP = 3;
  static final int LEAST = 24000, FIRST = 48000;

  final Object lock = new Object(); volatile boolean stopped, visible = true;
  Application app; Thread thread; WeakReference<Activity> on; WeakReference<ViewGroup> place; SurfaceView view; Surface surface; boolean using; int surfaceW, surfaceH;
  volatile int viewW, viewH; volatile float x = -1e4f, y = -1e4f, down, density = 1; volatile String gl = "OpenGL not started"; volatile int frames;
  final WeakHashMap<View, Drawable> cleared = new WeakHashMap<>(); final WeakHashMap<Window, Boolean> watched = new WeakHashMap<>();

  public static void start() { MAIN.post(() -> { try { if (one != null) one.end(); one = new Bg(); one.begin(); } catch (Throwable e) { log(1, "starting: " + e); } }); }
  public static void stop() { MAIN.post(() -> { try { if (one != null) one.end(); one = null; } catch (Throwable e) { log(1, "stopping: " + e); } }); }

  void begin() throws Exception {
    thread = new Thread(this, "sunbird-phone-shader"); thread.start();
    app = (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null); app.registerActivityLifecycleCallbacks(this);
    tick.run(); MAIN.postDelayed(() -> { try { report(); } catch (Throwable e) { log(2, "reporting: " + e); } }, 15000);
  }
  /** The theme can change at any time, and Discord builds its screens late, so look again now and then. */
  final Runnable tick = new Runnable() { public void run() {
    if (stopped) return;
    try { ViewGroup g = find(); if (g != null) { solid(g.getRootView()); solid(g); attach(g, wanted()); } stage(); } catch (Throwable e) { log(1, "watching: " + e); }
    MAIN.postDelayed(this, 1000);
  } };
  void end() { stopped = true; MAIN.removeCallbacks(tick); mark(false); if (app != null) app.unregisterActivityLifecycleCallbacks(this); restore(); drop(); synchronized (lock) { lock.notifyAll(); } }

  /** The view holding Discord's whole screen: from the screen Android last showed, or by looking through the open windows. */
  ViewGroup find() {
    Activity a = on == null ? null : on.get(); if (a != null) { View c = a.findViewById(android.R.id.content); if (c instanceof ViewGroup) return keep((ViewGroup) c, a); }
    ViewGroup old = place == null ? null : place.get(); if (old != null && old.isAttachedToWindow()) return old;
    if (Build.VERSION.SDK_INT >= 29) for (View root : WindowInspector.getGlobalWindowViews()) {
      View c = root.findViewById(android.R.id.content); ViewGroup.LayoutParams p = root.getLayoutParams();
      if (!(c instanceof ViewGroup) || !(p instanceof WindowManager.LayoutParams) || ((WindowManager.LayoutParams) p).type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION) continue;
      ViewGroup g = (ViewGroup) c; Activity found = null; for (int i = 0; i < g.getChildCount() && found == null; i++) found = activity(g.getChildAt(i).getContext());
      if (found != null) on = new WeakReference<>(found); return keep(g, found);
    }
    return null;
  }
  ViewGroup keep(ViewGroup g, Activity a) { place = new WeakReference<>(g); density = g.getResources().getDisplayMetrics().density; if (a != null) watch(a.getWindow()); return g; }
  static Activity activity(Context c) { for (int i = 0; i < 10 && c != null; i++) { if (c instanceof Activity) return (Activity) c; c = c instanceof ContextWrapper ? ((ContextWrapper) c).getBaseContext() : null; } return null; }

  /** Android doesn't wipe what nothing covers, so see-through screens smear unless something solid is behind them. It stays on stop, as the theme may still be see-through. */
  static void solid(View v) { Drawable d = v.getBackground(); if (d == null || d.getOpacity() != PixelFormat.OPAQUE) v.setBackgroundColor(Color.BLACK); }

  void drop() { SurfaceView v = view; view = null; if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v); }
  void attach(ViewGroup g, boolean w) {
    if (!w) { if (view != null) { drop(); restore(); mark(false); } return; }
    if (g.getChildCount() == 0) return;
    if (view != null && view.getParent() == g && g.indexOfChild(view) == 0) { if (frames > 0) clear(g); return; }
    drop(); SurfaceView v = new SurfaceView(g.getContext()); v.getHolder().setFormat(PixelFormat.OPAQUE); v.getHolder().addCallback(this);
    v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS); v.setClickable(false); v.setFocusable(false);
    v.addOnLayoutChangeListener((q, l, t, r, b, a1, a2, a3, a4) -> { viewW = r - l; viewH = b - t; });
    view = v; if (visible) mark(true); g.addView(v, 0, new ViewGroup.LayoutParams(-1, -1)); log(2, "added behind " + g.getContext().getClass().getName());
  }
  /** Plain opaque backgrounds on the outermost full-size views would hide the picture. Kept, to put back. */
  void clear(ViewGroup g) { for (int i = 0; i < g.getChildCount(); i++) clear(g.getChildAt(i), g.getWidth(), g.getHeight(), 0); }
  void clear(View v, int w, int h, int depth) {
    if (v == view || v.getWidth() < w || v.getHeight() < h * 9 / 10) return; Drawable d = v.getBackground();
    if (d instanceof ColorDrawable && ((ColorDrawable) d).getAlpha() == 255) { if (!cleared.containsKey(v)) log(2, "cleared " + v.getClass().getName() + " #" + Integer.toHexString(((ColorDrawable) d).getColor())); cleared.put(v, d); v.setBackground(null); }
    if (depth < 1 && v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) clear(((ViewGroup) v).getChildAt(i), w, h, depth + 1);
  }
  void restore() { for (Map.Entry<View, Drawable> e : cleared.entrySet()) if (e.getKey() != null && e.getKey().getBackground() == null) e.getKey().setBackground(e.getValue()); cleared.clear(); }

  /** How far the drawing got, kept for the plugin's message. */
  void stage() {
    ViewGroup g = place == null ? null : place.get(); SurfaceView v = view;
    log(9, (g == null ? "no Discord screen found" : "screen " + g.getWidth() + "x" + g.getHeight()) + (v == null ? ", picture not added" : v.isShown() ? "" : ", picture hidden") + (surface == null ? ", no surface" : "") + (visible ? "" : ", paused") + ", " + (thread.isAlive() ? gl : "drawing thread ended"));
  }
  /** Logs which views could hide the picture: kinds, sizes and colors only, never what they say. */
  void report() {
    log(2, "phone " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", frames drawn " + frames + ", theme shader " + wanted() + ", " + gl);
    ViewGroup g = place == null ? null : place.get(); if (stopped || g == null) return; StringBuilder out = new StringBuilder("views:"); list(g.getRootView(), 0, out, new int[]{40}); log(2, out.toString());
  }
  void list(View v, int depth, StringBuilder out, int[] left) {
    if (left[0]-- <= 0 || depth > 9) return; Drawable d = v.getBackground(); out.append('\n'); for (int i = 0; i < depth; i++) out.append(' ');
    out.append(v.getClass().getName()).append(' ').append(v.getWidth()).append('x').append(v.getHeight()).append(v == view ? " (the shader)" : "").append(d == null ? "" : d instanceof ColorDrawable ? " #" + Integer.toHexString(((ColorDrawable) d).getColor()) : " " + d.getClass().getSimpleName());
    if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { View c = ((ViewGroup) v).getChildAt(i); if (c.getWidth() * 2 >= v.getWidth() && c.getHeight() * 2 >= v.getHeight()) list(c, depth + 1, out, left); }
  }

  /** Listens to touches on their way to Discord, without taking any. */
  void watch(Window w) {
    if (w == null || watched.containsKey(w)) return; final Window.Callback old = w.getCallback(); if (old == null) return; watched.put(w, true); final WeakReference<Bg> me = new WeakReference<>(this);
    w.setCallback((Window.Callback) Proxy.newProxyInstance(Bg.class.getClassLoader(), new Class<?>[]{Window.Callback.class}, (p, m, args) -> {
      if (args != null && args.length == 1 && args[0] instanceof MotionEvent && m.getName().equals("dispatchTouchEvent")) { Bg b = me.get(); MotionEvent e = (MotionEvent) args[0]; if (b != null) { b.x = e.getX(); b.y = e.getY(); int k = e.getActionMasked(); b.down = k == MotionEvent.ACTION_UP || k == MotionEvent.ACTION_CANCEL ? 0 : 1; } }
      try { return m.invoke(old, args); } catch (InvocationTargetException e) { throw e.getCause(); } }));
  }

  public void surfaceCreated(SurfaceHolder h) {}
  public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) { synchronized (lock) { surface = h.getSurface(); surfaceW = w; surfaceH = ht; lock.notifyAll(); } }
  /** Android takes the surface back when this returns, so wait for the strip being drawn. */
  public void surfaceDestroyed(SurfaceHolder h) {
    synchronized (lock) { surface = null; lock.notifyAll(); long until = SystemClock.elapsedRealtime() + 1000; while (using && SystemClock.elapsedRealtime() < until) try { lock.wait(50); } catch (InterruptedException e) { return; } }
  }
  public void onActivityResumed(Activity a) { try { on = new WeakReference<>(a); visible = true; if (view != null) mark(true); synchronized (lock) { lock.notifyAll(); } } catch (Throwable e) { log(1, "resuming: " + e); } }
  public void onActivityPaused(Activity a) { if (on == null || on.get() == null || on.get() == a) { visible = false; mark(false); } }
  public void onActivityDestroyed(Activity a) { if (on != null && on.get() == a) { drop(); on = null; place = null; } }
  public void onActivityCreated(Activity a, Bundle b) {} public void onActivityStarted(Activity a) {} public void onActivityStopped(Activity a) {} public void onActivitySaveInstanceState(Activity a, Bundle b) {}

  /* ---- drawing, all on its own thread */
  static final String VERTEX = "#version 300 es\nvoid main(){gl_Position=vec4(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.,0.,1.);}";
  EGLDisplay dpy; EGLContext ctx; EGLConfig cfg; EGLSurface out = EGL14.EGL_NO_SURFACE; Surface drawing; int have = -1, main, state, ubo, pic, w, h, frame, counted; int[] tex = new int[2], fbo = new int[2]; String[] names; boolean half, settled, tooHeavy; int pixels = FIRST; float spent, average, perRow = 1; long began = SystemClock.elapsedRealtime();
  final ByteBuffer block = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());

  public void run() {
    android.os.Process.setThreadPriority(5); // after Discord, but not on the slowest cores only
    try { open(); while (!stopped) { long t = SystemClock.elapsedRealtime(); long next = 300; try { next = step(); } catch (Throwable e) { log(1, "drawing: " + e); have = Integer.MIN_VALUE; next = 3000; } finally { synchronized (lock) { using = false; lock.notifyAll(); } }
        long left = next - (SystemClock.elapsedRealtime() - t); synchronized (lock) { if (!stopped && left > 0) lock.wait(left); } } }
    catch (Throwable e) { log(1, "drawing stopped: " + e); } finally { try { letGo(); if (dpy != null && ctx != null) EGL14.eglDestroyContext(dpy, ctx); } catch (Throwable e) { log(1, "closing: " + e); } }
  }
  void open() {
    dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY); int[] v = new int[2]; if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw new RuntimeException("no EGL");
    EGLConfig[] c = new EGLConfig[1]; int[] n = new int[1]; EGL14.eglChooseConfig(dpy, new int[]{EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE}, 0, c, 0, 1, n, 0); if (n[0] < 1) throw new RuntimeException("this phone has no OpenGL ES 3");
    cfg = c[0]; ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{0x3098, 3, 0x3100, 0x3103 /* low priority, Discord goes first */, EGL14.EGL_NONE}, 0);
    if (ctx == EGL14.EGL_NO_CONTEXT) ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{0x3098, 3, EGL14.EGL_NONE}, 0); if (ctx == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("no OpenGL context");
  }
  void letGo() { if (out != EGL14.EGL_NO_SURFACE) { EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT); EGL14.eglDestroySurface(dpy, out); out = EGL14.EGL_NO_SURFACE; } drawing = null; }

  /** Asks Android for a layer of about `count` pixels, which it stretches over the screen. */
  void resize(int count) {
    pixels = Math.max(LEAST, Math.min(count, viewW * viewH / 4)); double s = Math.sqrt((double) pixels / Math.max(1, viewW * viewH)); int nw = Math.max(16, (int) (viewW * s)), nh = Math.max(16, (int) (viewH * s));
    if (Math.abs(nw - surfaceW) < 4 && Math.abs(nh - surfaceH) < 4) return; SurfaceView v = view; if (v != null) MAIN.post(() -> v.getHolder().setFixedSize(nw, nh));
  }

  /** Draws one frame. Returns the milliseconds from its start to the next one's. */
  long step() {
    Surface s; int sw, sh; synchronized (lock) { s = surface; sw = surfaceW; sh = surfaceH; using = s != null; }
    if (s == null || !s.isValid()) { letGo(); return 300; } if (!visible || !wanted() || viewW == 0) return 300;
    if (sw > 1 && Math.abs((float) sw / sh - (float) viewW / viewH) > .05f || sw * sh > pixels * 1.2f + 4000) { resize(pixels); return 60; }
    boolean sized = s != drawing || sw != w || sh != h;
    if (sized) { letGo(); out = EGL14.eglCreateWindowSurface(dpy, cfg, s, new int[]{EGL14.EGL_NONE}, 0); if (out == null || out == EGL14.EGL_NO_SURFACE) { out = EGL14.EGL_NO_SURFACE; throw new RuntimeException("no drawing surface"); } drawing = s; w = sw; h = sh; frame = counted = 0; average = 0; }
    if (!EGL14.eglMakeCurrent(dpy, out, out, ctx)) throw new RuntimeException("OpenGL error " + EGL14.eglGetError());
    if (ubo == 0) { int[] b = new int[1]; GLES30.glGenBuffers(1, b, 0); ubo = b[0]; GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, ubo); GLES30.glBufferData(GLES30.GL_UNIFORM_BUFFER, UNIFORM_BYTES, null, GLES30.GL_DYNAMIC_DRAW); int[] a = new int[1]; GLES30.glGenVertexArrays(1, a, 0); GLES30.glBindVertexArray(a[0]); String ext = GLES30.glGetString(GLES30.GL_EXTENSIONS); half = ext.contains("EXT_color_buffer_float") || ext.contains("EXT_color_buffer_half_float"); gl = GLES30.glGetString(GLES30.GL_RENDERER); log(2, "drawing with " + gl); }
    String[] p = program(have);
    if (p != null || frames == 0 && frame == 0) { /* black at once, not whatever was there, while a new shader compiles */ GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glDisable(GLES30.GL_SCISSOR_TEST); GLES30.glClearColor(0, 0, 0, 1); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); EGL14.eglSwapBuffers(dpy, out); }
    if (p != null) { load(p); settled = tooHeavy = false; counted = 0; average = 0; perRow = 1; }
    if (main == 0 || tooHeavy) return 500;
    if (state != 0 && (sized || p != null)) buffers();
    block.clear(); uniforms(block, w, h, x * w / viewW, y * h / viewH, (SystemClock.elapsedRealtime() - began) / 1000f, density * w / viewW, 1, down, frame); block.clear();
    GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, ubo); GLES30.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, UNIFORM_BYTES, block); GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, ubo); GLES30.glViewport(0, 0, w, h); GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
    spent = 0; int read = frame & 1;
    if (state != 0) { if (!pass(state, fbo[1 - read], tex[read], names[5], names[6])) return 300; read = 1 - read; }
    if (!pass(main, 0, tex[read], names[3], names[4])) return 300;
    if (!EGL14.eglSwapBuffers(dpy, out)) { letGo(); return 100; } frame++; frames++;
    return pace();
  }

  /** Fits the picture into the budget: by its size first, then by showing fewer frames. */
  long pace() {
    if (++counted <= 3) return 60; // the first frames still finish compiling
    average = average == 0 ? spent : average * .85f + spent * .15f;
    if (counted == 12) { if (average > 400 && pixels <= LEAST) { tooHeavy = true; log(1, "this theme is too heavy for this phone, showing a still picture (" + Math.round(average) + " ms a frame)"); return 500; }
      float fits = pixels * BUDGET / Math.max(.2f, average); if (!settled || average > BUDGET * 1.5f) { settled = pixels <= LEAST || fits > pixels * .8f; if (fits < pixels * .8f || fits > pixels * 1.3f) resize((int) (fits * .9f)); } }
    else if (counted > 90 && average > BUDGET * 1.6f && pixels > LEAST) { counted = 3; resize((int) (pixels * BUDGET / average * .9f)); }
    long every = Math.max(33, Math.round(average * 33 / BUDGET)); every = Math.min(every, 1000);
    if (counted % 30 == 0) gl = names == null ? gl : w + "x" + h + ", " + Math.round(average * 10) / 10f + " ms a frame, " + 1000 / every + " fps, " + GLES30.glGetString(GLES30.GL_RENDERER);
    return every;
  }

  /** Draws in strips with a rest between them, so Discord's own drawing gets in. False when the surface went away. */
  boolean pass(int p, int target, int buffer, String b, String i) {
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target); GLES30.glUseProgram(p); GLES30.glUniform1f(GLES30.glGetUniformLocation(p, "sunbird_height"), h); bind(p, 0, buffer, b); bind(p, 1, pic, i); float worst = .001f;
    for (int row = 0; row < h; ) {
      int rows = Math.max(1, Math.min(h - row, counted < 2 ? 8 : (int) (STRIP / perRow))); long t = SystemClock.elapsedRealtimeNanos();
      GLES30.glScissor(0, row, w, rows); GLES30.glClearColor(0, 0, 0, target == 0 ? 1 : 0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3); GLES30.glFinish();
      float ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6f; spent += ms; row += rows; worst = Math.max(worst, ms / rows); if (counted >= 2 && ms > STRIP * 2) perRow = Math.max(perRow, ms / rows);
      synchronized (lock) { if (surface != drawing || stopped) return false; } if (row < h && ms > 1) SystemClock.sleep(Math.min(20, Math.round(ms)));
    }
    if (target == 0) perRow = Math.max(.01f, perRow * .7f + worst * .3f); return true;
  }
  void bind(int p, int unit, int t, String name) { if (name.isEmpty()) return; GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t); GLES30.glUniform1i(GLES30.glGetUniformLocation(p, name), unit); }
  void load(String[] p) {
    have = Integer.parseInt(p[0]); if (main != 0) GLES30.glDeleteProgram(main); if (state != 0) GLES30.glDeleteProgram(state); main = state = 0; names = p; frame = 0; if (p[1].isEmpty()) return; long t = SystemClock.elapsedRealtime(); gl = "preparing the shader";
    try { int m = link(p[1]), s = p[2].isEmpty() ? 0 : link(p[2]); main = m; state = s; } catch (RuntimeException e) { gl = "shader refused"; log(1, "this phone can't run the theme's shader: " + e.getMessage()); return; }
    int[] z = pictureSize(); if (z != null) { ByteBuffer d = ByteBuffer.allocateDirect(z[0] * z[1] * 4); picture(d); d.clear(); if (pic == 0) pic = texture(); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pic); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, z[0], z[1], 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, d); }
    gl = "shader ready"; log(2, "shader ready in " + (SystemClock.elapsedRealtime() - t) + " ms, drawing " + w + "x" + h);
  }
  static int texture() { int[] t = new int[1]; GLES30.glGenTextures(1, t, 0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0]); for (int k : new int[]{GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER}) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_NEAREST); for (int k : new int[]{GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T}) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_CLAMP_TO_EDGE); return t[0]; }
  void buffers() {
    GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
    for (int i = 0; i < 2; i++) { if (tex[i] == 0) tex[i] = texture(); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[i]); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, half ? GLES30.GL_RGBA16F : GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, half ? GLES30.GL_HALF_FLOAT : GLES30.GL_UNSIGNED_BYTE, null);
      if (fbo[i] == 0) GLES30.glGenFramebuffers(1, fbo, i); GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i]); GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[i], 0); GLES30.glClearColor(0, 0, 0, 0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); } frame = 0;
  }
  static int link(String f) { int p = GLES30.glCreateProgram(); for (int k = 0; k < 2; k++) { int s = GLES30.glCreateShader(k == 0 ? GLES30.GL_VERTEX_SHADER : GLES30.GL_FRAGMENT_SHADER); GLES30.glShaderSource(s, k == 0 ? VERTEX : f); GLES30.glCompileShader(s); int[] ok = new int[1]; GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0); if (ok[0] == 0) throw new RuntimeException(GLES30.glGetShaderInfoLog(s)); GLES30.glAttachShader(p, s); GLES30.glDeleteShader(s); }
    GLES30.glLinkProgram(p); int[] ok = new int[1]; GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0); if (ok[0] == 0) throw new RuntimeException(GLES30.glGetProgramInfoLog(p)); int[] n = new int[1]; GLES30.glGetProgramiv(p, GLES30.GL_ACTIVE_UNIFORM_BLOCKS, n, 0); for (int i = 0; i < n[0]; i++) GLES30.glUniformBlockBinding(p, i, 0); return p; }
}
