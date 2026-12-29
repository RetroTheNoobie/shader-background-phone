//! Draws a theme's background shader behind Discord on Android. The theme and
//! shader reading is shader-background's (acasamit, mantikafasi; EUPL-1.2).
#![allow(dead_code)]

use std::{ffi::c_void, panic::AssertUnwindSafe, sync::{PoisonError, RwLock}};

macro_rules! info { ($($arg:tt)*) => { $crate::log(2, &format!($($arg)*)) }; }
macro_rules! warn { ($($arg:tt)*) => { $crate::log(1, &format!($($arg)*)) }; }

mod background;
mod clock;
mod css;
mod events;
#[cfg(target_os = "android")] mod java;
mod params;
mod phone;
mod picture;
mod shader;
#[cfg(target_os = "android")] mod symbols;
#[cfg(test)] mod tests;
mod theme;

pub type Reply = unsafe extern "C" fn(slot: *mut c_void, bytes: *const u8, len: usize);

/// The start of Sunbird's `Api`, all this library uses.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct Api {
   version: u32,
   context: usize,
   log:     unsafe extern "C" fn(usize, u32, *const u8, usize),
   hook:    *const c_void,
   unhook:  *const c_void,
   query:   unsafe extern "C" fn(usize, *const u8, usize, Reply, *mut c_void) -> i32,
}
// SAFETY: function pointers into Sunbird, callable from any thread.
unsafe impl Send for Api {}
unsafe impl Sync for Api {}

static API: RwLock<Option<Api>> = RwLock::new(None);
fn api() -> Option<Api> { *API.read().unwrap_or_else(PoisonError::into_inner) }

/// The last problem, for the plugin to show on screen.
static PROBLEM: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());
/// How far the drawing got, as the Java half last said.
static STAGE: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());
/// Whether the shader stays off, as Discord died with it on screen last time.
pub static HELD: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// There while the shader is on screen. Leaving Discord removes it, so one
/// found at the start means Discord died while drawing.
static MARKER: std::sync::Mutex<Option<std::path::PathBuf>> = std::sync::Mutex::new(None);

pub fn mark(drawing: bool) {
   if let Some(path) = &*MARKER.lock().unwrap_or_else(PoisonError::into_inner) {
      let _ = if drawing { std::fs::write(path, b"") } else { std::fs::remove_file(path) };
   }
}
/// Frames drawn since the library loaded.
pub static FRAMES: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

fn log(level: u32, text: &str) {
   if level == 9 { text.clone_into(&mut STAGE.lock().unwrap_or_else(PoisonError::into_inner)); return; }
   if level <= 1 { text.clone_into(&mut PROBLEM.lock().unwrap_or_else(PoisonError::into_inner)); }
   match api() { Some(api) => unsafe { (api.log)(api.context, level, text.as_ptr(), text.len()) }, None => eprintln!("{text}") }
}
fn guard<T>(fallback: T, f: impl FnOnce() -> T) -> T { std::panic::catch_unwind(AssertUnwindSafe(f)).unwrap_or(fallback) }

unsafe extern "C" fn take(slot: *mut c_void, bytes: *const u8, len: usize) {
   if !slot.is_null() && !bytes.is_null() { unsafe { *slot.cast::<Option<Vec<u8>>>() = Some(std::slice::from_raw_parts(bytes, len).to_vec()) }; }
}
fn query(what: &str) -> Option<String> {
   let api = api()?;
   let mut answer = None::<Vec<u8>>;
   unsafe { (api.query)(api.context, what.as_ptr(), what.len(), take, (&raw mut answer).cast()) };
   String::from_utf8(answer?).ok()
}

/// # Safety
/// `api` is null or Sunbird's.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn sunbird_native_init(api: *const Api) -> i32 {
   guard(-1, || {
      if api.is_null() { return -2; }
      if unsafe { (*api).version } != 1 { return -3; }
      *API.write().unwrap_or_else(PoisonError::into_inner) = Some(unsafe { *api });
      let Some(home) = query("home").map(std::path::PathBuf::from) else { return -4 };
      *background::THEMES.lock().unwrap_or_else(PoisonError::into_inner) = Some(theme::themes_dir(&home));
      let marker = home.join("shader-background-phone.drawing");
      let died = marker.exists();
      *MARKER.lock().unwrap_or_else(PoisonError::into_inner) = Some(marker);
      mark(false);
      HELD.store(died, std::sync::atomic::Ordering::Release);
      if died { warn!("Discord closed while the shader was on, so it stays off this time. Turn the plugin off and on to try again"); }
      theme::start(home);
      #[cfg(target_os = "android")]
      java::start();
      0
   })
}

#[unsafe(no_mangle)]
pub extern "C" fn sunbird_native_unload() {
   guard((), || { theme::stop(); #[cfg(target_os = "android")] java::stop(); });
}

/// # Safety
/// Called by Sunbird with `len` bytes at `arg`: a gateway event's name, a line break, its JSON.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn sunbird_shader_event(arg: *const u8, len: usize, _reply: Reply, _slot: *mut c_void) {
   if arg.is_null() { return; }
   let bytes = unsafe { std::slice::from_raw_parts(arg, len) };
   guard((), || if let Ok(text) = std::str::from_utf8(bytes) { let (name, data) = text.split_once('\n').unwrap_or((text, "")); events::record(name, &|| Some(data)); });
}

/// # Safety
/// Called by Sunbird. Answers `frames`, whether the theme has a shader (0 or 1) the
/// last problem and how far the drawing got, a line each.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn sunbird_shader_status(_arg: *const u8, _len: usize, reply: Reply, slot: *mut c_void) {
   guard((), || {
      let problem = PROBLEM.lock().unwrap_or_else(PoisonError::into_inner).replace('\n', " ");
      let stage = STAGE.lock().unwrap_or_else(PoisonError::into_inner).clone();
      let wanted = u8::from(background::WANTED.load(std::sync::atomic::Ordering::Acquire));
      let text = format!("{}\n{wanted}\n{problem}\n{stage}", FRAMES.load(std::sync::atomic::Ordering::Relaxed));
      unsafe { reply(slot, text.as_ptr(), text.len()) };
   });
}
