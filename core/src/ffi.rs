//! The Windows ABI uses integer handles, not borrowed pointers to Rust objects.
//! A reader holds its own Arc so closing another thread's handle unblocks it safely.
use crate::{Command, MusicCore};
use std::{
    collections::HashMap,
    ffi::{CStr, CString},
    os::raw::c_char,
    panic::{catch_unwind, AssertUnwindSafe},
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc, LazyLock, Mutex,
    },
};

static CORES: LazyLock<Mutex<HashMap<u64, Arc<MusicCore>>>> = LazyLock::new(Default::default);
static NEXT: AtomicU64 = AtomicU64::new(1);
fn handle(id: u64) -> Option<Arc<MusicCore>> {
    CORES.lock().ok()?.get(&id).cloned()
}
fn guard<T: Default>(f: impl FnOnce() -> Option<T>) -> T {
    catch_unwind(AssertUnwindSafe(f))
        .ok()
        .flatten()
        .unwrap_or_default()
}
unsafe fn string(s: *const c_char) -> Option<String> {
    if s.is_null() {
        return None;
    }
    // SAFETY: the ABI requires a NUL-terminated UTF-8 string valid for the duration of the call.
    unsafe { CStr::from_ptr(s) }
        .to_str()
        .ok()
        .map(str::to_owned)
}
#[no_mangle]
pub extern "C" fn bm_version() -> u32 {
    1
}

/// # Safety
/// Inputs must be valid null-terminated UTF-8 strings. No input memory is retained.
#[no_mangle]
pub unsafe extern "C" fn bm_open(
    directory: *const c_char,
    vault: *const c_char,
    legacy: *const c_char,
) -> u64 {
    guard(|| {
        let core = unsafe { MusicCore::new(string(directory)?, string(vault)?, string(legacy)?) };
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        CORES.lock().ok()?.insert(id, core);
        Some(id)
    })
}
/// # Safety
/// json must point to a null-terminated UTF-8 command for the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn bm_send(id: u64, json: *const c_char) -> i64 {
    guard(|| {
        let command: Command = serde_json::from_str(&unsafe { string(json)? }).ok()?;
        Some(handle(id)?.dispatch(command))
    })
}
/// Blocking read. A non-null result belongs to the caller until bm_free.
#[no_mangle]
pub extern "C" fn bm_next(id: u64) -> *mut c_char {
    guard(|| {
        let event = handle(id)?.next_event()?;
        let bytes = serde_json::to_vec(&event).ok()?;
        Some(CString::new(bytes).ok()?.into_raw())
    })
}
/// # Safety
/// Must be either null or a pointer returned by bm_next, released exactly once.
#[no_mangle]
pub unsafe extern "C" fn bm_free(value: *mut c_char) {
    if !value.is_null() {
        unsafe {
            drop(CString::from_raw(value));
        }
    }
}
#[no_mangle]
pub extern "C" fn bm_close(id: u64) {
    guard(|| {
        let core = CORES.lock().ok()?.remove(&id)?;
        core.shutdown();
        Some(())
    })
}

use crate::network::stream::MediaStream;
static MEDIA: LazyLock<Mutex<HashMap<u64, Arc<MediaStream>>>> = LazyLock::new(Default::default);
fn media(id: u64) -> Option<Arc<MediaStream>> {
    MEDIA.lock().ok()?.get(&id).cloned()
}

/// # Safety
/// Pass only the valid, NUL-terminated UTF-8 source from an AudioAction.
#[no_mangle]
pub unsafe extern "C" fn bm_media_open(source: *const c_char) -> u64 {
    guard(|| {
        let reader = MediaStream::new(&unsafe { string(source)? }).ok()?;
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        MEDIA.lock().ok()?.insert(id, Arc::new(reader));
        Some(id)
    })
}

/// Blocks on a native decoder worker. Zero means the URL could not be opened.
#[no_mangle]
pub extern "C" fn bm_media_length(id: u64) -> u64 {
    guard(|| media(id)?.length().ok())
}

/// # Safety
/// Output must be a pinned, writable, non-null buffer of at least count bytes.
/// No pointer is retained. Zero is EOF and -1 indicates a read error or cancellation.
#[no_mangle]
pub unsafe extern "C" fn bm_media_read(id: u64, offset: u64, buffer: *mut u8, count: u32) -> i64 {
    let size: Option<i64> = guard(|| {
        if buffer.is_null() || count > 16 * 1024 * 1024 {
            return None;
        }
        // SAFETY: the caller guarantees the buffer span for this synchronous operation.
        let output = unsafe { std::slice::from_raw_parts_mut(buffer, count as usize) };
        Some(Some(media(id)?.read_at(offset, output).ok()? as i64))
    });
    size.unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn bm_media_close(id: u64) {
    guard(|| {
        let stream = MEDIA.lock().ok()?.remove(&id)?;
        stream.close();
        Some(())
    })
}
