//! Capivara como biblioteca: o binário desktop/servidor (`main.rs`) e o app
//! Android (`android.rs`, carregado via JNI) usam exatamente o mesmo núcleo.

pub mod api;
pub mod engines;
pub mod host;
pub mod proc;
pub mod state;
pub mod transcribe;
pub mod whisper;
pub mod whisper_model;
#[cfg(not(target_os = "android"))]
pub mod window;
pub mod ytdlp;

#[cfg(target_os = "android")]
mod android;
