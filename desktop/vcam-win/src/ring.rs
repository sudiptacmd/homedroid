//! Single-writer shared-memory frame slot between `homedroid-desktop.exe` (writer) and the
//! virtual-camera media source DLL (reader). Frames are always 1280x720 BGRA; the writer
//! scales and letterboxes. A sequence counter (odd while writing) lets the reader copy
//! without locks and drop torn frames.
//!
//! The writer runs in the user's session, but Windows loads the media source into the Frame
//! Server service (LocalService, session 0), where `Local\` means another namespace. So the
//! writer creates the mapping in its own session and lets LocalService read it, and the reader
//! looks in its own session first, then in each active user session (`Session\<id>\`).
use std::sync::atomic::{AtomicU64, Ordering};
use windows::{
    core::{w, PCWSTR},
    Win32::{
        Foundation::{CloseHandle, LocalFree, HANDLE, HLOCAL, INVALID_HANDLE_VALUE},
        Security::{
            Authorization::{
                ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
            },
            PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES,
        },
        System::{
            Memory::{
                CreateFileMappingW, MapViewOfFile, OpenFileMappingW, UnmapViewOfFile,
                FILE_MAP_ALL_ACCESS, FILE_MAP_READ, MEMORY_MAPPED_VIEW_ADDRESS, PAGE_READWRITE,
            },
            RemoteDesktop::{
                WTSActive, WTSEnumerateSessionsW, WTSFreeMemory, WTSGetActiveConsoleSessionId,
                WTS_CURRENT_SERVER_HANDLE, WTS_SESSION_INFOW,
            },
        },
    },
};

pub const WIDTH: usize = 1280;
pub const HEIGHT: usize = 720;
pub const FRAME_BYTES: usize = WIDTH * HEIGHT * 4;
const HEADER: usize = 64;
const BASE_NAME: &str = "HomedroidVirtualCamera";
const NAME: PCWSTR = w!("Local\\HomedroidVirtualCamera");
/// SYSTEM and the owner (the companion's user) get full access; LocalService, which runs the
/// Frame Server that hosts the media source, may only read frames.
const SDDL: PCWSTR = w!("D:P(A;;GA;;;SY)(A;;GA;;;OW)(A;;GR;;;LS)");

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

/// Sessions a writer may be running in: the console first, then every active session.
fn user_sessions() -> Vec<u32> {
    let mut ids = Vec::new();
    unsafe {
        let console = WTSGetActiveConsoleSessionId();
        if console != u32::MAX {
            ids.push(console);
        }
        let mut info: *mut WTS_SESSION_INFOW = std::ptr::null_mut();
        let mut count = 0;
        if WTSEnumerateSessionsW(WTS_CURRENT_SERVER_HANDLE, 0, 1, &mut info, &mut count).is_ok() {
            for s in std::slice::from_raw_parts(info, count as usize) {
                if s.State == WTSActive && !ids.contains(&s.SessionId) {
                    ids.push(s.SessionId);
                }
            }
            WTSFreeMemory(info.cast());
        }
    }
    ids
}

pub struct Ring {
    map: HANDLE,
    view: MEMORY_MAPPED_VIEW_ADDRESS,
    writer: bool,
}

// The mapping is plain memory guarded by the sequence counter.
unsafe impl Send for Ring {}
unsafe impl Sync for Ring {}

impl Ring {
    pub fn create() -> windows::core::Result<Self> {
        unsafe {
            let mut sd = PSECURITY_DESCRIPTOR::default();
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                SDDL,
                SDDL_REVISION_1,
                &mut sd,
                None,
            )?;
            let sa = SECURITY_ATTRIBUTES {
                nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
                lpSecurityDescriptor: sd.0,
                bInheritHandle: false.into(),
            };
            let map = CreateFileMappingW(
                INVALID_HANDLE_VALUE,
                Some(&sa),
                PAGE_READWRITE,
                0,
                (HEADER + FRAME_BYTES) as u32,
                NAME,
            );
            let _ = LocalFree(HLOCAL(sd.0));
            let map = map?;
            let view = MapViewOfFile(map, FILE_MAP_ALL_ACCESS, 0, 0, HEADER + FRAME_BYTES);
            if view.Value.is_null() {
                let e = windows::core::Error::from_win32();
                let _ = CloseHandle(map);
                return Err(e);
            }
            Ok(Self {
                map,
                view,
                writer: true,
            })
        }
    }

    /// Opens the writer's mapping: this session's first, then each user session's.
    pub fn open() -> windows::core::Result<Self> {
        let mut result = Self::open_named(NAME);
        if result.is_ok() {
            return result;
        }
        for id in user_sessions() {
            let name = wide(&format!("Session\\{id}\\{BASE_NAME}"));
            result = Self::open_named(PCWSTR(name.as_ptr()));
            if result.is_ok() {
                break;
            }
        }
        result
    }

    fn open_named(name: PCWSTR) -> windows::core::Result<Self> {
        unsafe {
            let map = OpenFileMappingW(FILE_MAP_READ.0, false, name)?;
            let view = MapViewOfFile(map, FILE_MAP_READ, 0, 0, HEADER + FRAME_BYTES);
            if view.Value.is_null() {
                let e = windows::core::Error::from_win32();
                let _ = CloseHandle(map);
                return Err(e);
            }
            Ok(Self {
                map,
                view,
                writer: false,
            })
        }
    }

    fn base(&self) -> *mut u8 {
        self.view.Value.cast()
    }

    fn seq(&self) -> &AtomicU64 {
        // The view is page aligned and the counter lives at offset 0.
        unsafe { &*self.base().cast::<AtomicU64>() }
    }

    /// Scales (nearest neighbour, aspect preserved, black bars) and publishes an RGB24 frame.
    pub fn publish(&self, rgb: &[u8], w: usize, h: usize) -> windows::core::Result<()> {
        if !self.writer || w == 0 || h == 0 || rgb.len() != w * h * 3 {
            return Err(windows::core::Error::from(
                windows::Win32::Foundation::E_INVALIDARG,
            ));
        }
        let start = self.seq().load(Ordering::Relaxed) | 1;
        self.seq().store(start, Ordering::SeqCst);
        let dst = unsafe { std::slice::from_raw_parts_mut(self.base().add(HEADER), FRAME_BYTES) };
        scale_into(rgb, w, h, dst);
        self.seq().store(start + 1, Ordering::SeqCst);
        Ok(())
    }

    /// Copies the newest frame into `out` (FRAME_BYTES long). Returns its sequence number,
    /// or None if nothing was published yet or the frame was overwritten mid-copy.
    pub fn read(&self, out: &mut [u8]) -> Option<u64> {
        if out.len() != FRAME_BYTES {
            return None;
        }
        let before = self.seq().load(Ordering::SeqCst);
        if before == 0 || before & 1 == 1 {
            return None;
        }
        unsafe {
            std::ptr::copy_nonoverlapping(self.base().add(HEADER), out.as_mut_ptr(), FRAME_BYTES)
        };
        (self.seq().load(Ordering::SeqCst) == before).then_some(before)
    }
}

impl Drop for Ring {
    fn drop(&mut self) {
        unsafe {
            let _ = UnmapViewOfFile(self.view);
            let _ = CloseHandle(self.map);
        }
    }
}

/// RGB24 -> BGRA at WIDTH x HEIGHT, fit inside with black bars.
pub fn scale_into(rgb: &[u8], w: usize, h: usize, dst: &mut [u8]) {
    dst.fill(0);
    let (ow, oh) = if w * HEIGHT >= h * WIDTH {
        (WIDTH, (h * WIDTH / w).max(1))
    } else {
        ((w * HEIGHT / h).max(1), HEIGHT)
    };
    let (x0, y0) = ((WIDTH - ow) / 2, (HEIGHT - oh) / 2);
    for y in 0..oh {
        let sy = y * h / oh;
        let src_row = &rgb[sy * w * 3..(sy + 1) * w * 3];
        let dst_row = &mut dst[((y0 + y) * WIDTH + x0) * 4..((y0 + y) * WIDTH + x0 + ow) * 4];
        for (x, d) in dst_row.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            let s = &src_row[(x * w / ow) * 3..][..3];
            *d = [s[2], s[1], s[0], 255];
        }
    }
}
