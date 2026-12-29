package sb;

import android.app.*;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.*;
import android.opengl.*;
import android.os.*;
import android.view.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;

/** Puts a drawing surface behind Discord's own views and draws the theme's shader on it. */
public final class Bg implements TextureView.SurfaceTextureListener, Application.ActivityLifecycleCallbacks, Runnable {
  /** Null while nothing changed since `have`. Else: generation, main code, state code or "", then the uniform names of buffer and picture for main and for state. */
  static native String[] program(int have);
  static native int[] pictureSize();
  static native void picture(ByteBuffer into);
  static native void uniforms(ByteBuffer into, float w, float h, float x, float y, float t, float scale, float focused, float down, float frame);
  static native void log(int level, String text);
  /** Whether the theme on now has a shader. */
  static native boolean wanted();

  static Bg one; static final Handler MAIN = new Handler(Looper.getMainLooper());
  static final int UNIFORM_BYTES = 1024;
  volatile boolean stopped, visible; volatile SurfaceTexture surface; volatile int viewW, viewH; volatile float x = -1e4f, y = -1e4f, down, density = 1; volatile float share = .5f; volatile int frames; volatile String gl = "OpenGL not started";
  final Object lock = new Object(); Application app; Thread thread; WeakReference<Activity> on; TextureView view;
  final WeakHashMap<View, Drawable> cleared = new WeakHashMap<>(); final WeakHashMap<Window, Boolean> watched = new WeakHashMap<>();

  public static void start() { MAIN.post(() -> { try { if (one != null) one.end(); one = new Bg(); one.begin(); } catch (Throwable e) { log(1, "starting: " + e); } }); }
  public static void stop() { MAIN.post(() -> { try { if (one != null) one.end(); one = null; } catch (Throwable e) { log(1, "stopping: " + e); } }); }

  void begin() throws Exception {
    Class<?> at = Class.forName("android.app.ActivityThread"); Object now = at.getMethod("currentActivityThread").invoke(null);
    app = (Application) at.getMethod("currentApplication").invoke(null); app.registerActivityLifecycleCallbacks(this);
    // The drawing starts whatever happens here: a screen this misses is found when Discord next comes to the front.
    try { Field f = at.getDeclaredField("mActivities"); f.setAccessible(true);
      for (Object r : ((Map<?, ?>) f.get(now)).values()) { Field a = r.getClass().getDeclaredField("activity"); a.setAccessible(true); Activity act = (Activity) a.get(r); if (act == null) continue;
        boolean paused = false; try { Field p = r.getClass().getDeclaredField("paused"); p.setAccessible(true); paused = p.getBoolean(r); } catch (Exception e) { log(2, "assuming Discord is on screen"); } visible |= !paused; attach(act); }
    } catch (Exception e) { log(1, "couldn't find Discord's screen yet, leave Discord and come back: " + e); }
    thread = new Thread(this, "sunbird-phone-shader"); thread.start(); MAIN.postDelayed(tick, 500); MAIN.postDelayed(() -> { try { report(); } catch (Throwable e) { log(1, "reporting: " + e); } }, 15000);
  }
  /** The theme can change at any time, and Discord builds its screens late, so look again now and then. */
  final Runnable tick = new Runnable() { public void run() { if (stopped) return; try { Activity a = on == null ? null : on.get(); boolean w = wanted(); if (view != null) view.setVisibility(w ? View.VISIBLE : View.GONE); if (a != null && w) { attach(a); if (frames > 0) clear(a); } else if (!w) restore(); stage(); } catch (Throwable e) { log(1, "watching: " + e); } MAIN.postDelayed(this, 1000); } };

  void end() { stopped = true; MAIN.removeCallbacks(tick); if (app != null) app.unregisterActivityLifecycleCallbacks(this); restore(); drop(); synchronized (lock) { lock.notifyAll(); } }
  void drop() { TextureView v = view; view = null; if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v); }

  void attach(Activity a) {
    View c = a.findViewById(android.R.id.content); if (!(c instanceof ViewGroup) || ((ViewGroup) c).getChildCount() == 0) { on = new WeakReference<>(a); return; }
    ViewGroup g = (ViewGroup) c; on = new WeakReference<>(a); density = a.getResources().getDisplayMetrics().density; watch(a.getWindow());
    // Android doesn't wipe what nothing covers, so see-through screens smear unless something solid is behind them. Left in place on stop, as the theme may still be see-through.
    if (!(g.getBackground() instanceof ColorDrawable) || ((ColorDrawable) g.getBackground()).getAlpha() != 255) g.setBackgroundColor(Color.BLACK);
    if (view != null && view.getParent() == g) { if (g.indexOfChild(view) != 0) { drop(); } else return; }
    drop(); TextureView v = new TextureView(a); v.setOpaque(true); v.setScaleY(-1); /* OpenGL counts rows from the bottom, the themes from the top */ v.setSurfaceTextureListener(this);
    v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS); v.setClickable(false); v.setFocusable(false); view = v; g.addView(v, 0, new ViewGroup.LayoutParams(-1, -1)); log(2, "added behind " + a.getClass().getName());
  }
  /** Plain opaque backgrounds on the outermost full-size views would hide everything. Kept, to put back. */
  void clear(Activity a) { View c = a.findViewById(android.R.id.content); if (c instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) c).getChildCount(); i++) clear(((ViewGroup) c).getChildAt(i), c.getWidth(), c.getHeight(), 0); }
  void clear(View v, int w, int h, int depth) {
    if (v == view || v.getWidth() < w || v.getHeight() < h * 9 / 10) return; Drawable d = v.getBackground();
    if (depth < 2 && d instanceof ColorDrawable && ((ColorDrawable) d).getAlpha() == 255) { if (!cleared.containsKey(v)) log(2, "cleared " + v.getClass().getName() + " #" + Integer.toHexString(((ColorDrawable) d).getColor())); cleared.put(v, d); v.setBackground(null); }
    if (depth < 2 && v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) clear(((ViewGroup) v).getChildAt(i), w, h, depth + 1);
  }
  /** How far the drawing got, kept for the plugin's message. */
  void stage() {
    Activity a = on == null ? null : on.get(); TextureView v = view;
    log(9, (a == null ? "no Discord screen found" : "screen " + a.getClass().getName()) + (v == null ? ", picture not added" : ", picture " + v.getWidth() + "x" + v.getHeight() + (v.isShown() ? "" : " hidden") + (v.isHardwareAccelerated() ? "" : " without the graphics chip")) + (surface == null ? ", no surface" : "") + (visible ? "" : ", paused") + ", " + (thread != null && thread.isAlive() ? gl : "drawing thread ended"));
  }
  /** Logs which views could hide the picture: kinds, sizes and colors only, never what they say. */
  void report() {
    Activity a = on == null ? null : on.get(); log(2, "phone " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", frames drawn " + frames + ", theme shader " + wanted() + ", size " + Math.round(share * 100) + "%");
    if (stopped || a == null) return; StringBuilder out = new StringBuilder("views:"); list(a.getWindow().getDecorView(), 0, out, new int[]{40}); log(2, out.toString());
  }
  void list(View v, int depth, StringBuilder out, int[] left) {
    if (left[0]-- <= 0 || depth > 9) return; Drawable d = v.getBackground(); out.append('\n'); for (int i = 0; i < depth; i++) out.append(' ');
    out.append(v.getClass().getName()).append(' ').append(v.getWidth()).append('x').append(v.getHeight()).append(v == view ? " (the shader)" : "").append(d == null ? "" : d instanceof ColorDrawable ? " #" + Integer.toHexString(((ColorDrawable) d).getColor()) : " " + d.getClass().getSimpleName());
    if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { View c = ((ViewGroup) v).getChildAt(i); if (c.getWidth() * 2 >= v.getWidth() && c.getHeight() * 2 >= v.getHeight()) list(c, depth + 1, out, left); }
  }
  void restore() { for (Map.Entry<View, Drawable> e : cleared.entrySet()) if (e.getKey() != null && e.getKey().getBackground() == null) e.getKey().setBackground(e.getValue()); cleared.clear(); }

  /** Listens to touches on their way to Discord, without taking any. */
  void watch(Window w) {
    if (w == null || watched.containsKey(w)) return; final Window.Callback old = w.getCallback(); if (old == null) return; watched.put(w, true); final WeakReference<Bg> me = new WeakReference<>(this);
    w.setCallback((Window.Callback) Proxy.newProxyInstance(Bg.class.getClassLoader(), new Class<?>[]{Window.Callback.class}, (p, m, args) -> {
      if (args != null && args.length == 1 && args[0] instanceof MotionEvent && m.getName().equals("dispatchTouchEvent")) { Bg b = me.get(); MotionEvent e = (MotionEvent) args[0]; if (b != null) { b.x = e.getX(); b.y = e.getY(); int k = e.getActionMasked(); b.down = k == MotionEvent.ACTION_UP || k == MotionEvent.ACTION_CANCEL ? 0 : 1; } }
      try { return m.invoke(old, args); } catch (InvocationTargetException e) { throw e.getCause(); } }));
  }

  public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { synchronized (lock) { viewW = w; viewH = h; surface = s; lock.notifyAll(); } }
  public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { viewW = w; viewH = h; }
  /** The drawing thread lets go of it and frees it, so it never draws on a dead one. */
  public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { synchronized (lock) { if (surface == s) surface = null; lock.notifyAll(); } return false; }
  public void onSurfaceTextureUpdated(SurfaceTexture s) {}
  public void onActivityResumed(Activity a) { try { visible = true; attach(a); synchronized (lock) { lock.notifyAll(); } } catch (Throwable e) { log(1, "resuming: " + e); } }
  public void onActivityPaused(Activity a) { if (on != null && on.get() == a) visible = false; }
  public void onActivityDestroyed(Activity a) { if (on != null && on.get() == a) { drop(); on = null; } }
  public void onActivityCreated(Activity a, Bundle b) {} public void onActivityStarted(Activity a) {} public void onActivityStopped(Activity a) {} public void onActivitySaveInstanceState(Activity a, Bundle b) {}

  /* ---- drawing, all on its own thread */
  static final String VERTEX = "#version 300 es\nvoid main(){gl_Position=vec4(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.,0.,1.);}";
  EGLDisplay dpy; EGLContext ctx; EGLConfig cfg; EGLSurface out = EGL14.EGL_NO_SURFACE; SurfaceTexture drawing; int have = -1, main, state, ubo, pic, w, h, frame, slow, drawn; int[] tex = new int[2], fbo = new int[2]; String[] names; boolean half; long began = SystemClock.elapsedRealtime();
  final ByteBuffer block = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());

  public void run() {
    try { open(); while (!stopped) { long t = SystemClock.elapsedRealtime(); boolean drew = false; try { drew = step(); } catch (Throwable e) { log(1, "drawing: " + e); have = Integer.MIN_VALUE; Thread.sleep(2000); }
        long left = 33 - (SystemClock.elapsedRealtime() - t); synchronized (lock) { if (!stopped) { if (!drew) lock.wait(300); else if (left > 0) lock.wait(left); } } } }
    catch (Throwable e) { log(1, "drawing stopped: " + e); } finally { try { close(); } catch (Throwable e) { log(1, "closing: " + e); } }
  }
  void open() {
    dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY); int[] v = new int[2]; if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw new RuntimeException("no EGL");
    EGLConfig[] c = new EGLConfig[1]; int[] n = new int[1]; EGL14.eglChooseConfig(dpy, new int[]{EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE}, 0, c, 0, 1, n, 0); if (n[0] < 1) throw new RuntimeException("this phone has no OpenGL ES 3");
    cfg = c[0]; ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{0x3098, 3, 0x3100, 0x3103 /* low priority, Discord goes first */, EGL14.EGL_NONE}, 0);
    if (ctx == EGL14.EGL_NO_CONTEXT) ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{0x3098, 3, EGL14.EGL_NONE}, 0); if (ctx == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("no OpenGL context");
  }
  void letGo() { if (out != EGL14.EGL_NO_SURFACE) { EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT); EGL14.eglDestroySurface(dpy, out); out = EGL14.EGL_NO_SURFACE; } if (drawing != null) { drawing.release(); drawing = null; } }
  void close() { letGo(); if (dpy != null && ctx != null) EGL14.eglDestroyContext(dpy, ctx); }

  boolean step() {
    SurfaceTexture s; synchronized (lock) { s = surface; } if (s != drawing) { letGo(); if (s != null) drawing = s; w = 0; } if (s == null || !visible || !wanted()) return false;
    int nw = Math.max(16, Math.round(viewW * share)), nh = Math.max(16, Math.round(viewH * share)); boolean sized = nw != w || nh != h;
    if (sized) { if (out != EGL14.EGL_NO_SURFACE) { EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT); EGL14.eglDestroySurface(dpy, out); } s.setDefaultBufferSize(nw, nh); out = EGL14.eglCreateWindowSurface(dpy, cfg, s, new int[]{EGL14.EGL_NONE}, 0); if (out == EGL14.EGL_NO_SURFACE) throw new RuntimeException("no drawing surface"); w = nw; h = nh; frame = 0; }
    if (!EGL14.eglMakeCurrent(dpy, out, out, ctx)) throw new RuntimeException("OpenGL error " + EGL14.eglGetError());
    if (ubo == 0) { int[] b = new int[1]; GLES30.glGenBuffers(1, b, 0); ubo = b[0]; GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, ubo); GLES30.glBufferData(GLES30.GL_UNIFORM_BUFFER, UNIFORM_BYTES, null, GLES30.GL_DYNAMIC_DRAW); int[] a = new int[1]; GLES30.glGenVertexArrays(1, a, 0); GLES30.glBindVertexArray(a[0]); String ext = GLES30.glGetString(GLES30.GL_EXTENSIONS); half = ext.contains("EXT_color_buffer_float") || ext.contains("EXT_color_buffer_half_float"); gl = GLES30.glGetString(GLES30.GL_RENDERER); log(2, "drawing with " + gl); }
    String[] p = program(have); if (p != null) load(p); if (main == 0) { GLES30.glClearColor(0, 0, 0, 1); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); EGL14.eglSwapBuffers(dpy, out); return false; }
    if (state != 0 && (sized || p != null)) buffers();
    long t = SystemClock.elapsedRealtimeNanos(); block.clear(); uniforms(block, w, h, x * w / Math.max(1, viewW), y * h / Math.max(1, viewH), (SystemClock.elapsedRealtime() - began) / 1000f, density * w / Math.max(1, viewW), visible ? 1 : 0, down, frame); block.clear();
    GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, ubo); GLES30.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, UNIFORM_BYTES, block); GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, ubo); GLES30.glViewport(0, 0, w, h);
    int read = frame & 1; if (state != 0) { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[1 - read]); GLES30.glClearColor(0, 0, 0, 0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); pass(state, tex[read], names[5], names[6]); read = 1 - read; }
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); pass(main, tex[read], names[3], names[4]); GLES30.glFinish(); if (!EGL14.eglSwapBuffers(dpy, out)) { w = 0; return false; } frame++; drawn++; frames++;
    // too heavy for this phone: draw fewer pixels instead of making Discord stutter
    if ((SystemClock.elapsedRealtimeNanos() - t) / 1e6 > 24 && drawn > 20) { if (++slow > 25 && share > .2f) { share = Math.max(.2f, share * .75f); slow = drawn = 0; log(2, "drawing at " + Math.round(share * 100) + "% size to keep up"); } } else if (slow > 0) slow--;
    return true;
  }
  void pass(int p, int buffer, String b, String i) { GLES30.glUseProgram(p); bind(p, 0, buffer, b); bind(p, 1, pic, i); GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3); }
  void bind(int p, int unit, int t, String name) { if (name.isEmpty()) return; GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t); GLES30.glUniform1i(GLES30.glGetUniformLocation(p, name), unit); }
  void load(String[] p) {
    have = Integer.parseInt(p[0]); if (main != 0) GLES30.glDeleteProgram(main); if (state != 0) GLES30.glDeleteProgram(state); main = state = 0; names = p; frame = 0; slow = drawn = 0; if (p[1].isEmpty()) return; long t = SystemClock.elapsedRealtime();
    try { int m = link(p[1]), s = p[2].isEmpty() ? 0 : link(p[2]); main = m; state = s; } catch (RuntimeException e) { log(1, "this phone can't run the theme's shader: " + e.getMessage()); return; }
    int[] z = pictureSize(); if (z != null) { ByteBuffer d = ByteBuffer.allocateDirect(z[0] * z[1] * 4); picture(d); d.clear(); if (pic == 0) pic = texture(); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pic); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, z[0], z[1], 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, d); }
    log(2, "shader ready in " + (SystemClock.elapsedRealtime() - t) + " ms, drawing " + w + "x" + h);
  }
  static int texture() { int[] t = new int[1]; GLES30.glGenTextures(1, t, 0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0]); for (int k : new int[]{GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER}) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_NEAREST); for (int k : new int[]{GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T}) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_CLAMP_TO_EDGE); return t[0]; }
  void buffers() {
    for (int i = 0; i < 2; i++) { if (tex[i] == 0) tex[i] = texture(); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[i]); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, half ? GLES30.GL_RGBA16F : GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, half ? GLES30.GL_HALF_FLOAT : GLES30.GL_UNSIGNED_BYTE, null);
      if (fbo[i] == 0) GLES30.glGenFramebuffers(1, fbo, i); GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i]); GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[i], 0); GLES30.glClearColor(0, 0, 0, 0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); } frame = 0;
  }
  static int link(String f) { int p = GLES30.glCreateProgram(); for (int k = 0; k < 2; k++) { int s = GLES30.glCreateShader(k == 0 ? GLES30.GL_VERTEX_SHADER : GLES30.GL_FRAGMENT_SHADER); GLES30.glShaderSource(s, k == 0 ? VERTEX : f); GLES30.glCompileShader(s); int[] ok = new int[1]; GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0); if (ok[0] == 0) throw new RuntimeException(GLES30.glGetShaderInfoLog(s)); GLES30.glAttachShader(p, s); GLES30.glDeleteShader(s); }
    GLES30.glLinkProgram(p); int[] ok = new int[1]; GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0); if (ok[0] == 0) throw new RuntimeException(GLES30.glGetProgramInfoLog(p)); int[] n = new int[1]; GLES30.glGetProgramiv(p, GLES30.GL_ACTIVE_UNIFORM_BLOCKS, n, 0); for (int i = 0; i < n[0]; i++) GLES30.glUniformBlockBinding(p, i, 0); return p; }
}
