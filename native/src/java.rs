//! Loads the Java half (`java/sb/Bg.java`) into Discord and answers it.

use std::{ffi::c_void, sync::{Mutex, PoisonError, atomic::Ordering}};

use jni::{JNIEnv, JavaVM, NativeMethod, objects::{GlobalRef, JByteBuffer, JClass, JObject, JString, JValue}, sys::{JNI_OK, jboolean, jfloat, jint, jintArray, jobjectArray, jsize}};

use crate::{background::{GENERATION, WANTED, program}, clock, events, params, shader::Uniforms};

static CODE: &[u8] = include_bytes!("bg.dex");
static LOADED: Mutex<Option<GlobalRef>> = Mutex::new(None);

fn vm() -> Result<JavaVM, String> {
   type Get = unsafe extern "C" fn(*mut *mut jni::sys::JavaVM, jsize, *mut jsize) -> jint;
   // The order Sunbird looks in: Android 12 and later give it to apps, before that only libart's own table has it.
   let name = c"JNI_GetCreatedJavaVMs";
   let mut found = unsafe { libc::dlsym(libc::RTLD_DEFAULT, name.as_ptr()) };
   if found.is_null() {
      let helper = unsafe { libc::dlopen(c"libnativehelper.so".as_ptr(), libc::RTLD_NOW) };
      if !helper.is_null() { found = unsafe { libc::dlsym(helper, name.as_ptr()) }; }
   }
   if found.is_null() { found = crate::symbols::library_symbol(b"libart.so", name.to_bytes()); }
   if found.is_null() { return Err("Android's Java isn't where it should be".to_owned()); }
   let get: Get = unsafe { std::mem::transmute::<*mut c_void, Get>(found) };
   let (mut vm, mut count) = (std::ptr::null_mut(), 0);
   if unsafe { get(&raw mut vm, 1, &raw mut count) } != JNI_OK || count < 1 { return Err("no Java running".to_owned()); }
   unsafe { JavaVM::from_raw(vm) }.map_err(|err| err.to_string())
}

/// Runs `work` on a thread of its own: Java dies when entered from the
/// stack plugins run on.
fn with_java(work: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<()> + Send + 'static) {
   let spawned = std::thread::Builder::new().name("sunbird-shader-java".to_owned()).spawn(move || {
      crate::guard((), || {
         let done = vm().and_then(|vm| {
            let mut env = vm.attach_current_thread().map_err(|err| err.to_string())?;
            let done = work(&mut env).map_err(|err| err.to_string());
            if env.exception_check().unwrap_or(false) { let _ = env.exception_describe(); let _ = env.exception_clear(); }
            done
         });
         if let Err(err) = done { warn!("starting the drawing: {err}"); }
      });
   });
   if let Err(err) = spawned { warn!("no thread for Java: {err}"); }
}

pub fn start() {
   with_java(|env| {
      let mut loaded = LOADED.lock().unwrap_or_else(PoisonError::into_inner);
      if loaded.is_none() {
         let bytes = env.byte_array_from_slice(CODE)?;
         let buffer = env.call_static_method("java/nio/ByteBuffer", "wrap", "([B)Ljava/nio/ByteBuffer;", &[JValue::Object(&bytes)])?.l()?;
         let parent = env.call_static_method("java/lang/ClassLoader", "getSystemClassLoader", "()Ljava/lang/ClassLoader;", &[])?.l()?;
         let loader = env.new_object("dalvik/system/InMemoryDexClassLoader", "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V", &[JValue::Object(&buffer), JValue::Object(&parent)])?;
         let name = env.new_string("sb.Bg")?;
         let class = JClass::from(env.call_method(&loader, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;", &[JValue::Object(&name)])?.l()?);
         let native = |name: &str, sig: &str, fn_ptr: *mut c_void| NativeMethod { name: name.into(), sig: sig.into(), fn_ptr };
         env.register_native_methods(&class, &[
            native("program", "(I)[Ljava/lang/String;", give_program as *mut c_void),
            native("pictureSize", "()[I", picture_size as *mut c_void),
            native("picture", "(Ljava/nio/ByteBuffer;)V", picture as *mut c_void),
            native("uniforms", "(Ljava/nio/ByteBuffer;FFFFFFFFF)V", uniforms as *mut c_void),
            native("log", "(ILjava/lang/String;)V", log as *mut c_void),
            native("wanted", "()Z", wanted as *mut c_void),
            native("mark", "(Z)V", mark as *mut c_void),
         ])?;
         *loaded = Some(env.new_global_ref(&class)?);
      }
      call(env, loaded.as_ref(), "start")
   });
}

pub fn stop() { with_java(|env| { let loaded = LOADED.lock().unwrap_or_else(PoisonError::into_inner); call(env, loaded.as_ref(), "stop") }); }

fn call(env: &mut JNIEnv, class: Option<&GlobalRef>, name: &str) -> jni::errors::Result<()> {
   let Some(class) = class else { return Ok(()) };
   let class = JClass::from(env.new_local_ref(class.as_obj())?);
   env.call_static_method(&class, name, "()V", &[]).map(|_| ())
}

extern "system" fn give_program(mut env: JNIEnv, _: JClass, have: jint) -> jobjectArray {
   crate::guard(std::ptr::null_mut(), || {
      let now = GENERATION.load(Ordering::Acquire);
      if now == have { return std::ptr::null_mut(); }
      let made = program();
      let state = made.as_ref().and_then(|made| made.state.as_ref());
      let main = made.as_ref().map(|made| &made.main);
      let number = now.to_string();
      let texts = [number.as_str(), main.map_or("", |p| &p.code), state.map_or("", |p| &p.code), main.map_or("", |p| &p.buffer), main.map_or("", |p| &p.image), state.map_or("", |p| &p.buffer), state.map_or("", |p| &p.image)];
      let fill = |env: &mut JNIEnv| -> jni::errors::Result<jobjectArray> {
         let list = env.new_object_array(7, "java/lang/String", JObject::null())?;
         for (at, text) in (0..).zip(texts) { let text = env.new_string(text)?; env.set_object_array_element(&list, at, text)?; }
         Ok(list.into_raw())
      };
      fill(&mut env).unwrap_or(std::ptr::null_mut())
   })
}

extern "system" fn picture_size(env: JNIEnv, _: JClass) -> jintArray {
   crate::guard(std::ptr::null_mut(), || {
      let Some(size) = program().and_then(|made| made.image.as_ref().map(|image| [image.width.cast_signed(), image.height.cast_signed()])) else { return std::ptr::null_mut() };
      let Ok(array) = env.new_int_array(2) else { return std::ptr::null_mut() };
      if env.set_int_array_region(&array, 0, &size).is_err() { return std::ptr::null_mut(); }
      array.into_raw()
   })
}

fn copy(env: &JNIEnv, into: &JByteBuffer, bytes: &[u8]) {
   if let (Ok(to), Ok(room)) = (env.get_direct_buffer_address(into), env.get_direct_buffer_capacity(into)) { unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), to, bytes.len().min(room)) }; }
}
extern "system" fn picture(env: JNIEnv, _: JClass, into: JByteBuffer) { crate::guard((), || if let Some(made) = program() && let Some(image) = &made.image { copy(&env, &into, &image.rgba); }); }

extern "system" fn uniforms(env: JNIEnv, _: JClass, into: JByteBuffer, w: jfloat, h: jfloat, x: jfloat, y: jfloat, time: jfloat, scale: jfloat, focused: jfloat, down: jfloat, frame: jfloat) {
   crate::guard((), || {
      crate::FRAMES.fetch_add(1, Ordering::Relaxed);
      let all = Uniforms { resolution: [w, h], mouse: [x, y], time, scale, focused, mouse_down: down, discord: events::signals(), frame, date: clock::date(), param: params::block(), ..Uniforms::default() };
      copy(&env, &into, unsafe { std::slice::from_raw_parts((&raw const all).cast::<u8>(), size_of::<Uniforms>()) });
   });
}
extern "system" fn log(mut env: JNIEnv, _: JClass, level: jint, text: JString) { crate::guard((), || if let Ok(text) = env.get_string(&text) { crate::log(level.unsigned_abs(), &String::from(text)); }); }
extern "system" fn wanted(_: JNIEnv, _: JClass) -> jboolean { u8::from(WANTED.load(Ordering::Acquire) && !crate::HELD.load(Ordering::Acquire)) }
extern "system" fn mark(_: JNIEnv, _: JClass, drawing: jboolean) { crate::guard((), || crate::mark(drawing != 0)); }
