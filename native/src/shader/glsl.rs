//! Writes the theme's shader as GLSL ES 3.00, which every phone since
//! Android 9 draws.

use naga::{
   ShaderStage,
   proc::{BoundsCheckPolicies, BoundsCheckPolicy},
   back::glsl as out,
};

use super::{
   BUFFER_BINDING,
   CLAMPED,
   Checked,
   IMAGE_BINDING,
   ShaderError,
   check,
};
use crate::{
   css::ShaderSource,
   picture::Picture,
};

/// OpenGL ES 3.0 can't ask a picture how many sizes it holds, which clamping
/// its reads needs. [`super::BUFFER_PRELUDE`] and [`super::IMAGE_PRELUDE`]
/// clamp them already.
const POLICIES: BoundsCheckPolicies = BoundsCheckPolicies { image_load: BoundsCheckPolicy::Unchecked, ..CLAMPED };

pub struct Pass {
   pub code:   String,
   /// The uniform names of the buffer and the picture, empty when unread.
   pub buffer: String,
   pub image:  String,
}

pub struct Glsl {
   pub main:  Pass,
   pub state: Option<Pass>,
   pub image: Option<Picture>,
}

pub fn glsl(source: &ShaderSource) -> Result<Glsl, ShaderError> {
   let (Checked { module, fragment, state, .. }, info) = check(source, 100)?;
   let options = out::Options {
      version: out::Version::Embedded { version: 300, is_webgl: false },
      writer_flags: out::WriterFlags::empty(),
      ..out::Options::default()
   };
   let write = |entry: &str| {
      let pipeline = out::PipelineOptions {
         shader_stage: ShaderStage::Fragment,
         entry_point:  entry.to_owned(),
         multiview:    None,
      };
      let failed = |err: out::Error| ShaderError::plain(format!("writing OpenGL for {entry}: {err}"));
      let mut code = String::new();
      let names = out::Writer::new(&mut code, &module, &info, &options, &pipeline, POLICIES)
         .map_err(failed)?
         .write()
         .map_err(failed)?;
      let name = |binding| {
         names
            .texture_mapping
            .iter()
            .find(|(_, map)| module.global_variables[map.texture].binding == Some(binding))
            .map_or_else(String::new, |(name, _)| name.clone())
      };
      let (buffer, image) = (name(BUFFER_BINDING), name(IMAGE_BINDING));
      Ok(Pass { code: unreserved(&code), buffer, image })
   };
   let mut main = write(&fragment)?;
   main.code = from_top(&main.code);
   Ok(Glsl {
      main,
      state: state.as_deref().map(write).transpose()?,
      image: None,
   })
}

/// The pass on screen counts its rows from the bottom and themes from the top.
/// The buffer keeps the order it is read in, so only this pass is turned.
fn from_top(code: &str) -> String {
   let (version, rest) = code.split_once('\n').unwrap_or((code, ""));
   let rest = rest.replace("gl_FragCoord", "sunbird_position").replace("dFdy(", "-dFdy(");
   format!(
      "{version}\nuniform highp float sunbird_height;\n#define sunbird_position \
       vec4(gl_FragCoord.x, sunbird_height - gl_FragCoord.y, gl_FragCoord.zw)\n{rest}"
   )
}

/// naga numbers a theme's `gl` as `gl_1`, but OpenGL keeps every name starting
/// with `gl_` for itself.
fn unreserved(code: &str) -> String {
   let mut out = String::with_capacity(code.len());
   let mut rest = code;
   while let Some(at) = rest.find("gl_") {
      let (before, from) = rest.split_at(at);
      out.push_str(before);
      let starts = !before.ends_with(|c: char| c.is_ascii_alphanumeric() || c == '_');
      let numbered = from[3..].starts_with(|c: char| c.is_ascii_digit());
      out.push_str(if starts && numbered { "sunbird_gl_" } else { "gl_" });
      rest = &from[3..];
   }
   out.push_str(rest);
   out
}

#[test]
fn renames_only_numbered_gl() {
   assert_eq!(unreserved("float gl_1 = gl_FragCoord.x + agl_1;"), "float sunbird_gl_1 = gl_FragCoord.x + agl_1;");
}
