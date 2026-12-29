//! Sunbird paints a theme holding an `@shader` with solid colors on phones, as
//! nothing drew one there. So each such theme gets a copy named "(phone)" with
//! its shader tucked into a comment only this library reads, which keeps its
//! see-through colors. The originals are never written to.

use std::{collections::HashMap, fs, path::Path, sync::{Mutex, PoisonError}, time::SystemTime};

use base64::{Engine as _, engine::general_purpose::STANDARD};

use crate::css::{self, ShaderSource, Theme};

const MARK: &str = "/* sunbird-phone-shader ";
const END: &str = ".phone.theme.css";

/// `css` as its phone copy, or none when it has no shader.
pub fn convert(css: &str) -> Option<String> {
   if css.contains(MARK) {
      return None;
   }
   let (mut plain, shader) = css::extract(css);
   let shader = shader?;
   if let Some(at) = plain.find("@name ") {
      let end = plain[at..].find('\n').map_or(plain.len(), |end| at + end);
      let end = at + plain[at..end].trim_end().len();
      plain.insert_str(end, " (phone)");
   }
   Some(format!("{plain}\n{MARK}{} {} */\n", shader.line, STANDARD.encode(&shader.code)))
}

/// Reads a theme, or a phone copy with its shader.
pub fn read(css: &str) -> Theme {
   let Some((plain, rest)) = css.split_once(MARK) else {
      return css::parse_css(css);
   };
   let shader = rest.split_once(" */").and_then(|(held, _)| {
      let (line, code) = held.split_once(' ')?;
      Some((line.parse::<u32>().ok()?, String::from_utf8(STANDARD.decode(code).ok()?).ok()?))
   });
   let mut theme = css::parse_css(plain);
   if let Some((line, code)) = shader {
      // Parsed as the block it was, so its tags are read the same way.
      let block = css::extract(&format!("@shader background {{{code}}}")).1;
      theme.shader = block.map(|block| ShaderSource { line, ..block });
   }
   theme
}

/// Makes or refreshes the copies of what is new in `dir`.
pub fn copy_all(dir: &Path) {
   static DONE: Mutex<Option<HashMap<String, SystemTime>>> = Mutex::new(None);
   let mut done = DONE.lock().unwrap_or_else(PoisonError::into_inner);
   let done = done.get_or_insert_default();
   let Ok(entries) = fs::read_dir(dir) else { return };
   for entry in entries.flatten() {
      let Ok(name) = entry.file_name().into_string() else { continue };
      let Some(stem) = name.strip_suffix(".theme.css") else { continue };
      let Some(changed) = entry.metadata().ok().and_then(|meta| meta.modified().ok()) else { continue };
      if stem.ends_with(".phone") || done.get(&name) == Some(&changed) {
         continue;
      }
      done.insert(name.clone(), changed);
      let Some(copy) = fs::read_to_string(entry.path()).ok().and_then(|css| convert(&css)) else { continue };
      let to = dir.join(format!("{stem}{END}"));
      if fs::read_to_string(&to).is_ok_and(|old| old == copy) {
         continue;
      }
      // Never over a file someone else made.
      if fs::read_to_string(&to).is_ok_and(|old| !old.contains(MARK)) {
         continue;
      }
      let part = dir.join(format!("{stem}.phone.part"));
      match fs::write(&part, copy).and_then(|()| fs::rename(&part, &to)) {
         Ok(()) => info!("made {stem}{END}, pick it in Themes to see the shader"),
         Err(err) => warn!("making {stem}{END}: {err}"),
      }
   }
}
