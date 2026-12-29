//! Every theme in `SHADER_THEMES` goes through its phone copy and out as GLSL,
//! written to `SHADER_OUT` for a real OpenGL ES to compile.
use crate::{background, params, phone};

#[test]
fn installed_themes_translate() {
   let (Ok(dir), Ok(out)) = (std::env::var("SHADER_THEMES"), std::env::var("SHADER_OUT")) else { return };
   *background::THEMES.lock().unwrap() = Some(dir.clone().into());
   let mut failed = Vec::new();
   for entry in std::fs::read_dir(&dir).unwrap().flatten() {
      let name = entry.file_name().into_string().unwrap();
      if !name.ends_with(".theme.css") { continue }
      let css = std::fs::read_to_string(entry.path()).unwrap();
      let Some(copy) = phone::convert(&css) else { eprintln!("{name}: no shader"); continue };
      assert!(!crate::css::extract(&copy).1.is_some(), "{name}: Sunbird would still see a shader");
      let (own, mut theme) = (crate::css::parse_css(&css), phone::read(&copy));
      assert_eq!((own.root, own.dark, own.light, own.images.len(), own.params.len()), (theme.root.clone(), theme.dark.clone(), theme.light.clone(), theme.images.len(), theme.params.len()), "{name}");
      let shader = theme.shader.as_mut().unwrap();
      assert_eq!(shader.code.trim(), own.shader.unwrap().code.trim(), "{name}");
      shader.params = params::types(&theme.params);
      match background::build(shader, theme.image.as_deref(), &theme.images) {
         Ok(made) => { std::fs::write(format!("{out}/{name}.main.frag"), &made.main.code).unwrap(); if let Some(state) = &made.state { std::fs::write(format!("{out}/{name}.state.frag"), &state.code).unwrap(); }
            params::set_params(&theme.params);
            let uniforms = crate::shader::Uniforms { param: params::block(), date: [2026.0, 11.0, 29.0, 80000.0], ..Default::default() };
            std::fs::write(format!("{out}/{name}.block"), unsafe { std::slice::from_raw_parts((&raw const uniforms).cast::<u8>(), size_of_val(&uniforms)) }).unwrap();
            eprintln!("{name}: ok, {} bytes, state {}, buffer '{}', picture '{}' {:?}", made.main.code.len(), made.state.is_some(), made.main.buffer, made.main.image, made.image.map(|i| (i.width, i.height))); },
         Err(err) => failed.push(format!("{name}: {err}")),
      }
   }
   assert!(failed.is_empty(), "{failed:#?}");
}
