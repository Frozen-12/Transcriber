//! Windows DLL with the tinyasr C API (include/tinyasr.h, include/tinylid.h), same idea as upstream web/wasm.
#![allow(unsafe_code)]

pub use tinyasr;

/// n bytes, 16-byte aligned.
#[unsafe(no_mangle)]
pub extern "C" fn tinyasr_alloc(n: usize) -> *mut u8 {
    let l = core::alloc::Layout::from_size_align(n.max(1), 16).unwrap();
    unsafe { std::alloc::alloc(l) }
}

/// # Safety: p came from tinyasr_alloc(n).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_dealloc(p: *mut u8, n: usize) {
    let l = core::alloc::Layout::from_size_align(n.max(1), 16).unwrap();
    unsafe { std::alloc::dealloc(p, l) }
}
