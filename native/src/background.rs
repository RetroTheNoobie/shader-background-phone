//! Holds the shader the theme asks for, translated, for the drawing thread.

use std::{path::PathBuf, sync::{Arc, Mutex, PoisonError, atomic::{AtomicBool, AtomicI32, Ordering}}};

use crate::{css::{Backdrop, Placed, ShaderSource}, events, picture::{self, Picture}, shader::{self, Glsl}};

pub static WANTED: AtomicBool = AtomicBool::new(false);
pub static GENERATION: AtomicI32 = AtomicI32::new(0);
static PROGRAM: Mutex<Option<Arc<Glsl>>> = Mutex::new(None);
pub static THEMES: Mutex<Option<PathBuf>> = Mutex::new(None);

pub fn program() -> Option<Arc<Glsl>> { PROGRAM.lock().unwrap_or_else(PoisonError::into_inner).clone() }

pub fn build(source: &ShaderSource, image: Option<&str>, images: &[(String, String)]) -> Result<Glsl, String> {
   if !shader::reads_image(source) { return shader::glsl(source).map_err(|err| err.to_string()); }
   let (picture, placed) = pictures(image, images);
   let mut made = shader::glsl(&ShaderSource { images: placed, ..source.clone() }).map_err(|err| err.to_string())?;
   made.image = Some(picture);
   Ok(made)
}

/// Runs on the theme watcher's thread, so a slow shader holds up nothing.
pub fn set(source: Option<&ShaderSource>, _resolution: u8, image: Option<&str>, images: &[(String, String)], _fallback: [f32; 4], _backdrop: Backdrop) {
   let made = source.and_then(|source| build(source, image, images).inspect_err(|err| warn!("theme shader: {err}")).ok());
   WANTED.store(made.is_some(), Ordering::Release);
   events::listen(made.is_some());
   *PROGRAM.lock().unwrap_or_else(PoisonError::into_inner) = made.map(Arc::new);
   GENERATION.fetch_add(1, Ordering::AcqRel);
}

fn pictures(image: Option<&str>, images: &[(String, String)]) -> (Picture, Vec<Placed>) {
   let dir = THEMES.lock().unwrap_or_else(PoisonError::into_inner).clone().unwrap_or_default();
   let load = |image: &str, share| picture::load(image, &dir, share).unwrap_or_else(|err| { warn!("theme shader: a picture: {err}, reading black instead"); Picture::missing() });
   if images.is_empty() { return (image.map_or_else(Picture::missing, |image| load(image, picture::share(1))), Vec::new()); }
   let share = picture::share(images.len() + usize::from(image.is_some()));
   let all = std::iter::once(image.map_or_else(Picture::missing, |image| load(image, share))).chain(images.iter().map(|(_, image)| load(image, share))).collect();
   let (picture, rects) = picture::pack(all);
   let placed = std::iter::once("").chain(images.iter().map(|(name, _)| name.as_str())).zip(rects).map(|(name, rect)| Placed { name: name.to_owned(), rect }).collect();
   (picture, placed)
}
