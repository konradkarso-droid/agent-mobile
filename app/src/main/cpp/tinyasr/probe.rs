// В публичном C API TinyASR детектор доступен только вместе с большой моделью.
// Через Rust API открываем один Silero. Состояние живёт до конца этой записи.
use std::ffi::{CStr, c_char, c_void};
use std::os::unix::ffi::OsStrExt;
use tinyasr::{Vad, VadState};

const FRAME: usize = 512; // Размер входа Silero при 16 кГц.
// Консервативная граница для пересмотра отказа, проверена на FLEURS и ESC-10.
// Это не проверка личности или обращения. Пение тоже может пройти.
const REQUIRED: usize = 10;
const THRESHOLD: f32 = 0.9;

/// path — путь из TinyPack. next заполняет не более capacity отсчётов,
/// возвращает их число, 0 в конце или отрицательный код при остановке.
/// Обе ссылки действительны только во время синхронного вызова из bridge.c.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tiny_voice_probe(
    path: *const c_char,
    ctx: *mut c_void,
    next: unsafe extern "C" fn(*mut c_void, *mut f32, i32) -> i32,
) -> i32 {
    let path = unsafe { CStr::from_ptr(path) };
    let Ok(bytes) = std::fs::read(std::ffi::OsStr::from_bytes(path.to_bytes())) else { return -1 };
    let Ok(model) = Vad::from_onnx(&bytes) else { return -1 };
    drop(bytes);
    let mut state = VadState::new();
    let mut run = 0;
    let mut buf = [0f32; FRAME * 16];
    loop {
        let n = unsafe { next(ctx, buf.as_mut_ptr(), buf.len() as i32) };
        if n <= 0 { return n; }
        if n as usize > buf.len() { return -1; }
        for frame in buf[..n as usize].chunks_exact(FRAME) {
            let score = model.chunk(&mut state, frame);
            if !score.is_finite() { return -1; }
            run = if score >= THRESHOLD { run + 1 } else { 0 };
            if run == REQUIRED { return 1; }
        }
    }
}
