//! Ganchos para o "hospedeiro" nativo do app (hoje: o app Android em Kotlin).
//! No desktop e no servidor ninguém registra nada e tudo segue como antes.

use std::path::Path;
use std::sync::OnceLock;

pub trait Host: Send + Sync {
    /// Um arquivo final ficou pronto (o Android avisa a galeria/MediaStore).
    fn file_ready(&self, path: &Path);
    /// Abre (`share = false`) ou compartilha (`share = true`) um arquivo com outro app.
    fn open(&self, path: &Path, share: bool);
    /// Usuário pediu para sair do app.
    fn quit(&self);
}

static HOST: OnceLock<Box<dyn Host>> = OnceLock::new();

pub fn set(h: Box<dyn Host>) {
    let _ = HOST.set(h);
}

pub fn get() -> Option<&'static dyn Host> {
    HOST.get().map(|b| b.as_ref())
}
