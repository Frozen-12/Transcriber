//! Android-обёртка tinyasr: cdylib с C API движка (tinyasr_*, tinylid_*).
//! Тот же приём, что в vendor/tinyasr (Windows DLL) и в upstream web/wasm.
#![allow(unsafe_code)]

pub use tinyasr;

/// n байт, выравнивание 16.
#[unsafe(no_mangle)]
pub extern "C" fn tinyasr_alloc(n: usize) -> *mut u8 {
    let l = core::alloc::Layout::from_size_align(n.max(1), 16).unwrap();
    unsafe { std::alloc::alloc(l) }
}

/// # Safety: p получен из tinyasr_alloc(n).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_dealloc(p: *mut u8, n: usize) {
    let l = core::alloc::Layout::from_size_align(n.max(1), 16).unwrap();
    unsafe { std::alloc::dealloc(p, l) }
}
