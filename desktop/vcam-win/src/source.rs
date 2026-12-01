//! IMFActivate (what Frame Server creates from the CLSID), IMFMediaSourceEx + IMFMediaStream2,
//! the class factory and the DLL exports.
use crate::ring::{Ring, FRAME_BYTES, HEIGHT, WIDTH};
use std::{
    ffi::c_void,
    sync::{
        atomic::{AtomicBool, AtomicU32, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use windows::{
    core::{
        implement, ComObject, IUnknown, Interface, Result, GUID, HRESULT, PCWSTR, PROPVARIANT,
        PWSTR,
    },
    Win32::{
        Foundation::{
            BOOL, CLASS_E_NOAGGREGATION, ERROR_SET_NOT_FOUND, E_FAIL, E_NOINTERFACE, E_NOTIMPL,
            E_POINTER, HINSTANCE, HMODULE, MAX_PATH, S_FALSE, S_OK,
        },
        Media::{
            KernelStreaming::{IKsControl, IKsControl_Impl, KSIDENTIFIER},
            MediaFoundation::*,
        },
        System::{
            Com::{IClassFactory, IClassFactory_Impl},
            LibraryLoader::GetModuleFileNameW,
            Registry::{
                RegCloseKey, RegCreateKeyExW, RegDeleteTreeW, RegSetValueExW, HKEY,
                HKEY_LOCAL_MACHINE, KEY_WRITE, REG_OPTION_NON_VOLATILE, REG_SZ,
            },
        },
    },
};

/// {6F3A82F0-5436-4C16-A591-888B064632A1}
pub const CLSID_HOMEDROID_VCAM: GUID = GUID::from_u128(0x6F3A82F0_5436_4C16_A591_888B064632A1);
const CLSID_KEY: &str = "SOFTWARE\\Classes\\CLSID\\{6F3A82F0-5436-4C16-A591-888B064632A1}";
const FPS: u64 = 30;
const FRAME_DURATION: i64 = 10_000_000 / FPS as i64;
/// PINNAME_VIDEO_CAPTURE
const PIN_VIDEO_CAPTURE: GUID = GUID::from_u128(0xfb6c4281_0353_11d1_905f_0000c0cc16ba);

static MODULE: Mutex<isize> = Mutex::new(0);

fn pack(hi: u32, lo: u32) -> u64 {
    (u64::from(hi) << 32) | u64::from(lo)
}

struct SendIface<T>(T);
unsafe impl<T> Send for SendIface<T> {}
unsafe impl<T> Sync for SendIface<T> {}

/// NV12 bytes per frame: a full-size Y plane, then interleaved U/V at quarter size.
const NV12_BYTES: usize = WIDTH * HEIGHT * 3 / 2;

fn media_type(subtype: &GUID, stride: i32, size: usize) -> Result<IMFMediaType> {
    unsafe {
        let t = MFCreateMediaType()?;
        t.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)?;
        t.SetGUID(&MF_MT_SUBTYPE, subtype)?;
        t.SetUINT64(&MF_MT_FRAME_SIZE, pack(WIDTH as u32, HEIGHT as u32))?;
        t.SetUINT64(&MF_MT_FRAME_RATE, pack(FPS as u32, 1))?;
        t.SetUINT64(&MF_MT_PIXEL_ASPECT_RATIO, pack(1, 1))?;
        t.SetUINT32(&MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive.0 as u32)?;
        t.SetUINT32(&MF_MT_ALL_SAMPLES_INDEPENDENT, 1)?;
        t.SetUINT32(&MF_MT_DEFAULT_STRIDE, stride as u32)?;
        t.SetUINT32(&MF_MT_SAMPLE_SIZE, size as u32)?;
        Ok(t)
    }
}

/// The formats offered, preferred first. NV12 is what cameras and video apps expect. RGB32 is
/// bottom-up (negative stride): DirectShow apps reached through Windows' bridge then see an
/// ordinary positive-height bitmap; top-down RGB32 left DirectShow graphs unable to connect.
fn media_types() -> Result<[IMFMediaType; 2]> {
    Ok([
        media_type(&MFVideoFormat_NV12, WIDTH as i32, NV12_BYTES)?,
        media_type(&MFVideoFormat_RGB32, -((WIDTH * 4) as i32), FRAME_BYTES)?,
    ])
}

/// BGRA (top-down, WIDTH x HEIGHT) to NV12 with BT.601 limited-range coefficients; each U/V
/// pair is the average of its 2x2 block.
pub(crate) fn bgra_to_nv12(src: &[u8], dst: &mut [u8]) {
    let (y_plane, uv_plane) = dst.split_at_mut(WIDTH * HEIGHT);
    let pixels = src.as_chunks::<4>().0;
    for (y, p) in y_plane.iter_mut().zip(pixels) {
        let (b, g, r) = (i32::from(p[0]), i32::from(p[1]), i32::from(p[2]));
        *y = (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16) as u8;
    }
    for (i, uv) in uv_plane.as_chunks_mut::<2>().0.iter_mut().enumerate() {
        // UV pair i covers pixels (2x, 2y) .. (2x + 1, 2y + 1).
        let (x, y) = (i % (WIDTH / 2) * 2, i / (WIDTH / 2) * 2);
        let (mut b, mut g, mut r) = (0, 0, 0);
        for p in [
            pixels[y * WIDTH + x],
            pixels[y * WIDTH + x + 1],
            pixels[(y + 1) * WIDTH + x],
            pixels[(y + 1) * WIDTH + x + 1],
        ] {
            b += i32::from(p[0]);
            g += i32::from(p[1]);
            r += i32::from(p[2]);
        }
        let (b, g, r) = (b / 4, g / 4, r / 4);
        uv[0] = (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128) as u8;
        uv[1] = (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128) as u8;
    }
}

/// Top-down BGRA to bottom-up (last row first), for the negative-stride RGB32 type.
pub(crate) fn flip_rows(src: &[u8], dst: &mut [u8]) {
    let rows = src.as_chunks::<{ WIDTH * 4 }>().0;
    for (d, s) in dst
        .as_chunks_mut::<{ WIDTH * 4 }>()
        .0
        .iter_mut()
        .zip(rows.iter().rev())
    {
        d.copy_from_slice(s);
    }
}
// ---------------------------------------------------------------- stream

struct Shared {
    queue: SendIface<IMFMediaEventQueue>,
    /// The stream's media types; the app picks one with SetCurrentMediaType.
    handler: SendIface<IMFMediaTypeHandler>,
    running: AtomicBool,
    shutdown: AtomicBool,
    /// Outstanding RequestSample calls.
    wanted: AtomicU32,
}

impl Shared {
    /// True when the app chose NV12 (the default), false for RGB32.
    fn wants_nv12(&self) -> bool {
        unsafe {
            self.handler
                .0
                .GetCurrentMediaType()
                .and_then(|t| t.GetGUID(&MF_MT_SUBTYPE))
        }
        .map_or(true, |s| s == MFVideoFormat_NV12)
    }
}

#[implement(IMFMediaStream2)]
struct Stream {
    shared: Arc<Shared>,
    source: SendIface<IMFMediaSource>,
    descriptor: SendIface<IMFStreamDescriptor>,
}

impl Stream {
    fn spawn_pacer(shared: Arc<Shared>) {
        std::thread::spawn(move || {
            let mut ring = Ring::open().ok();
            let mut looked = Instant::now();
            let mut frame = vec![0u8; FRAME_BYTES];
            let (mut nv12, mut rgb32) = (vec![0u8; NV12_BYTES], vec![0u8; FRAME_BYTES]);
            let mut next = Instant::now();
            while !shared.shutdown.load(Ordering::SeqCst) {
                next += Duration::from_nanos(1_000_000_000 / FPS);
                let now = Instant::now();
                if next > now {
                    std::thread::sleep(next - now);
                } else {
                    next = now;
                }
                if !shared.running.load(Ordering::SeqCst)
                    || shared.wanted.load(Ordering::SeqCst) == 0
                {
                    continue;
                }
                // Until the companion runs, look for its frames once a second (it walks sessions).
                if ring.is_none() && looked.elapsed() >= Duration::from_secs(1) {
                    looked = Instant::now();
                    ring = Ring::open().ok();
                }
                if ring.as_ref().and_then(|r| r.read(&mut frame)).is_none() && ring.is_none() {
                    frame.fill(0);
                }
                shared.wanted.fetch_sub(1, Ordering::SeqCst);
                // Media Foundation's clock, as the camera pipeline expects for live sources.
                let time = unsafe { MFGetSystemTime() };
                let out = if shared.wants_nv12() {
                    bgra_to_nv12(&frame, &mut nv12);
                    &nv12
                } else {
                    flip_rows(&frame, &mut rgb32);
                    &rgb32
                };
                // A failed sample (for example after Shutdown) is simply not delivered.
                let _ = unsafe { queue_sample(&shared.queue.0, out, time) };
            }
        });
    }
}

unsafe fn queue_sample(queue: &IMFMediaEventQueue, frame: &[u8], time: i64) -> Result<()> {
    let sample = MFCreateSample()?;
    let buffer = MFCreateMemoryBuffer(frame.len() as u32)?;
    let mut ptr = std::ptr::null_mut();
    buffer.Lock(&mut ptr, None, None)?;
    std::ptr::copy_nonoverlapping(frame.as_ptr(), ptr, frame.len());
    buffer.Unlock()?;
    buffer.SetCurrentLength(frame.len() as u32)?;
    sample.AddBuffer(&buffer)?;
    sample.SetSampleTime(time)?;
    sample.SetSampleDuration(FRAME_DURATION)?;
    queue.QueueEventParamUnk(MEMediaSample.0 as u32, &GUID::zeroed(), S_OK, &sample)
}

impl IMFMediaEventGenerator_Impl for Stream_Impl {
    fn GetEvent(&self, flags: MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS) -> Result<IMFMediaEvent> {
        unsafe { self.shared.queue.0.GetEvent(flags.0) }
    }
    fn BeginGetEvent(
        &self,
        callback: Option<&IMFAsyncCallback>,
        state: Option<&IUnknown>,
    ) -> Result<()> {
        unsafe { self.shared.queue.0.BeginGetEvent(callback, state) }
    }
    fn EndGetEvent(&self, result: Option<&IMFAsyncResult>) -> Result<IMFMediaEvent> {
        unsafe { self.shared.queue.0.EndGetEvent(result) }
    }
    fn QueueEvent(
        &self,
        met: u32,
        ext: *const GUID,
        status: HRESULT,
        value: *const PROPVARIANT,
    ) -> Result<()> {
        unsafe {
            self.shared
                .queue
                .0
                .QueueEventParamVar(met, ext, status, value)
        }
    }
}

impl IMFMediaStream_Impl for Stream_Impl {
    fn GetMediaSource(&self) -> Result<IMFMediaSource> {
        Ok(self.source.0.clone())
    }
    fn GetStreamDescriptor(&self) -> Result<IMFStreamDescriptor> {
        Ok(self.descriptor.0.clone())
    }
    fn RequestSample(&self, _token: Option<&IUnknown>) -> Result<()> {
        self.shared.wanted.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }
}

impl IMFMediaStream2_Impl for Stream_Impl {
    /// Frame Server starts and stops single streams this way, not only through the source.
    fn SetStreamState(&self, value: MF_STREAM_STATE) -> Result<()> {
        let run = value == MF_STREAM_STATE_RUNNING;
        if self.shared.running.swap(run, Ordering::SeqCst) == run {
            return Ok(());
        }
        let event = if run {
            MEStreamStarted
        } else {
            MEStreamStopped
        };
        unsafe {
            self.shared.queue.0.QueueEventParamVar(
                event.0 as u32,
                &GUID::zeroed(),
                S_OK,
                std::ptr::null(),
            )
        }
    }
    fn GetStreamState(&self) -> Result<MF_STREAM_STATE> {
        Ok(if self.shared.running.load(Ordering::SeqCst) {
            MF_STREAM_STATE_RUNNING
        } else {
            MF_STREAM_STATE_STOPPED
        })
    }
}

// ---------------------------------------------------------------- source

/// Marks a stream as the colour video-capture stream that Frame Server shares with apps.
unsafe fn tag_capture_stream(a: &IMFAttributes) -> Result<()> {
    a.SetGUID(&MF_DEVICESTREAM_STREAM_CATEGORY, &PIN_VIDEO_CAPTURE)?;
    a.SetUINT32(&MF_DEVICESTREAM_STREAM_ID, 0)?;
    a.SetUINT32(&MF_DEVICESTREAM_FRAMESERVER_SHARED, 1)?;
    a.SetUINT32(
        &MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES,
        MFFrameSourceTypes_Color.0 as u32,
    )
}

unsafe fn new_attributes(size: u32) -> Result<IMFAttributes> {
    let mut a = None;
    MFCreateAttributes(&mut a, size)?;
    a.ok_or_else(|| windows::core::Error::from(E_FAIL))
}

#[implement(IMFMediaSourceEx, IMFGetService, IKsControl)]
struct Source {
    queue: IMFMediaEventQueue,
    stream_shared: Arc<Shared>,
    stream: Mutex<Option<IMFMediaStream2>>,
    descriptor: IMFStreamDescriptor,
    announced: AtomicBool,
    /// Kept for the source's lifetime: Frame Server writes into these and reads them back.
    attributes: IMFAttributes,
    stream_attributes: IMFAttributes,
}

impl Source {
    fn create() -> Result<IMFMediaSourceEx> {
        unsafe {
            let [nv12, rgb32] = media_types()?;
            let descriptor = MFCreateStreamDescriptor(0, &[Some(nv12.clone()), Some(rgb32)])?;
            let handler = descriptor.GetMediaTypeHandler()?;
            handler.SetCurrentMediaType(&nv12)?;
            tag_capture_stream(&descriptor.cast()?)?;
            let stream_attributes = new_attributes(4)?;
            tag_capture_stream(&stream_attributes)?;
            let stream_shared = Arc::new(Shared {
                queue: SendIface(MFCreateEventQueue()?),
                handler: SendIface(handler),
                running: AtomicBool::new(false),
                shutdown: AtomicBool::new(false),
                wanted: AtomicU32::new(0),
            });
            let source = ComObject::new(Source {
                queue: MFCreateEventQueue()?,
                stream_shared: stream_shared.clone(),
                stream: Mutex::new(None),
                descriptor: descriptor.clone(),
                announced: AtomicBool::new(false),
                attributes: new_attributes(2)?,
                stream_attributes,
            });
            let iface: IMFMediaSourceEx = source.to_interface();
            let stream: IMFMediaStream2 = Stream {
                shared: stream_shared.clone(),
                source: SendIface(iface.cast()?),
                descriptor: SendIface(descriptor),
            }
            .into();
            *source
                .stream
                .lock()
                .map_err(|_| windows::core::Error::from(E_FAIL))? = Some(stream);
            Stream::spawn_pacer(stream_shared);
            Ok(iface)
        }
    }
}

impl IMFMediaEventGenerator_Impl for Source_Impl {
    fn GetEvent(&self, flags: MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS) -> Result<IMFMediaEvent> {
        unsafe { self.queue.GetEvent(flags.0) }
    }
    fn BeginGetEvent(
        &self,
        callback: Option<&IMFAsyncCallback>,
        state: Option<&IUnknown>,
    ) -> Result<()> {
        unsafe { self.queue.BeginGetEvent(callback, state) }
    }
    fn EndGetEvent(&self, result: Option<&IMFAsyncResult>) -> Result<IMFMediaEvent> {
        unsafe { self.queue.EndGetEvent(result) }
    }
    fn QueueEvent(
        &self,
        met: u32,
        ext: *const GUID,
        status: HRESULT,
        value: *const PROPVARIANT,
    ) -> Result<()> {
        unsafe { self.queue.QueueEventParamVar(met, ext, status, value) }
    }
}

impl IMFMediaSource_Impl for Source_Impl {
    fn GetCharacteristics(&self) -> Result<u32> {
        Ok(MFMEDIASOURCE_IS_LIVE.0 as u32)
    }
    fn CreatePresentationDescriptor(&self) -> Result<IMFPresentationDescriptor> {
        unsafe {
            let pd = MFCreatePresentationDescriptor(Some(&[Some(self.descriptor.clone())]))?;
            pd.SelectStream(0)?;
            Ok(pd)
        }
    }
    fn Start(
        &self,
        _pd: Option<&IMFPresentationDescriptor>,
        _time_format: *const GUID,
        start: *const PROPVARIANT,
    ) -> Result<()> {
        unsafe {
            let stream = self
                .stream
                .lock()
                .map_err(|_| windows::core::Error::from(E_FAIL))?
                .clone()
                .ok_or_else(|| windows::core::Error::from(E_FAIL))?;
            let event = if self.announced.swap(true, Ordering::SeqCst) {
                MEUpdatedStream
            } else {
                MENewStream
            };
            self.queue
                .QueueEventParamUnk(event.0 as u32, &GUID::zeroed(), S_OK, &stream)?;
            self.stream_shared.running.store(true, Ordering::SeqCst);
            self.stream_shared.queue.0.QueueEventParamVar(
                MEStreamStarted.0 as u32,
                &GUID::zeroed(),
                S_OK,
                std::ptr::null(),
            )?;
            self.queue
                .QueueEventParamVar(MESourceStarted.0 as u32, &GUID::zeroed(), S_OK, start)
        }
    }
    fn Stop(&self) -> Result<()> {
        unsafe {
            self.stream_shared.running.store(false, Ordering::SeqCst);
            self.stream_shared.queue.0.QueueEventParamVar(
                MEStreamStopped.0 as u32,
                &GUID::zeroed(),
                S_OK,
                std::ptr::null(),
            )?;
            self.queue.QueueEventParamVar(
                MESourceStopped.0 as u32,
                &GUID::zeroed(),
                S_OK,
                std::ptr::null(),
            )
        }
    }
    fn Pause(&self) -> Result<()> {
        Err(MF_E_INVALID_STATE_TRANSITION.into())
    }
    fn Shutdown(&self) -> Result<()> {
        unsafe {
            self.stream_shared.shutdown.store(true, Ordering::SeqCst);
            self.stream_shared.running.store(false, Ordering::SeqCst);
            let _ = self.stream_shared.queue.0.Shutdown();
            self.queue.Shutdown()
        }
    }
}

impl IMFMediaSourceEx_Impl for Source_Impl {
    fn GetSourceAttributes(&self) -> Result<IMFAttributes> {
        Ok(self.attributes.clone())
    }
    fn GetStreamAttributes(&self, id: u32) -> Result<IMFAttributes> {
        if id != 0 {
            return Err(MF_E_INVALIDSTREAMNUMBER.into());
        }
        Ok(self.stream_attributes.clone())
    }
    fn SetD3DManager(&self, _manager: Option<&IUnknown>) -> Result<()> {
        Ok(())
    }
}

impl IMFGetService_Impl for Source_Impl {
    fn GetService(
        &self,
        _service: *const GUID,
        _riid: *const GUID,
        _out: *mut *mut c_void,
    ) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
}

/// Frame Server asks every virtual camera source for IKsControl. This one has no custom
/// controls, so every property, method and event set is "not found" (as in Microsoft's sample).
impl IKsControl_Impl for Source_Impl {
    fn KsProperty(
        &self,
        _property: *const KSIDENTIFIER,
        _length: u32,
        _data: *mut c_void,
        _data_length: u32,
        _returned: *mut u32,
    ) -> Result<()> {
        Err(ERROR_SET_NOT_FOUND.to_hresult().into())
    }
    fn KsMethod(
        &self,
        _method: *const KSIDENTIFIER,
        _length: u32,
        _data: *mut c_void,
        _data_length: u32,
        _returned: *mut u32,
    ) -> Result<()> {
        Err(ERROR_SET_NOT_FOUND.to_hresult().into())
    }
    fn KsEvent(
        &self,
        _event: *const KSIDENTIFIER,
        _length: u32,
        _data: *mut c_void,
        _data_length: u32,
        _returned: *mut u32,
    ) -> Result<()> {
        Err(ERROR_SET_NOT_FOUND.to_hresult().into())
    }
}

// ---------------------------------------------------------------- activate

/// What the CLSID creates: Frame Server (and MFCreateVirtualCamera) ask for IMFActivate and
/// call ActivateObject for the media source. Attribute calls go to an ordinary store.
#[implement(IMFActivate)]
struct Activate {
    attrs: IMFAttributes,
    source: Mutex<Option<IMFMediaSourceEx>>,
}

impl Activate {
    fn create() -> Result<IMFActivate> {
        Ok(Activate {
            attrs: unsafe { new_attributes(1)? },
            source: Mutex::new(None),
        }
        .into())
    }
}

/// Calls an IMFAttributes method on the inner store through its vtable, unchanged.
macro_rules! store {
    ($s:ident . $m:ident ( $($a:expr),* )) => {
        unsafe { (Interface::vtable(&$s.attrs).$m)(Interface::as_raw(&$s.attrs) $(, $a)*).ok() }
    };
}
/// Same, for methods that return one value through their last pointer.
macro_rules! store_get {
    ($s:ident . $m:ident ( $($a:expr),* ) -> $t:ty) => {{
        let mut v = <$t>::default();
        store!($s.$m($($a,)* &mut v)).map(|_| v)
    }};
}

fn raw<T: Interface>(i: Option<&T>) -> *mut c_void {
    i.map_or(std::ptr::null_mut(), Interface::as_raw)
}

impl IMFAttributes_Impl for Activate_Impl {
    fn GetItem(&self, key: *const GUID, value: *mut PROPVARIANT) -> Result<()> {
        store!(self.GetItem(key, value.cast()))
    }
    fn GetItemType(&self, key: *const GUID) -> Result<MF_ATTRIBUTE_TYPE> {
        store_get!(self.GetItemType(key) -> MF_ATTRIBUTE_TYPE)
    }
    fn CompareItem(&self, key: *const GUID, value: *const PROPVARIANT) -> Result<BOOL> {
        store_get!(self.CompareItem(key, value.cast()) -> BOOL)
    }
    fn Compare(
        &self,
        theirs: Option<&IMFAttributes>,
        kind: MF_ATTRIBUTES_MATCH_TYPE,
    ) -> Result<BOOL> {
        store_get!(self.Compare(raw(theirs), kind) -> BOOL)
    }
    fn GetUINT32(&self, key: *const GUID) -> Result<u32> {
        store_get!(self.GetUINT32(key) -> u32)
    }
    fn GetUINT64(&self, key: *const GUID) -> Result<u64> {
        store_get!(self.GetUINT64(key) -> u64)
    }
    fn GetDouble(&self, key: *const GUID) -> Result<f64> {
        store_get!(self.GetDouble(key) -> f64)
    }
    fn GetGUID(&self, key: *const GUID) -> Result<GUID> {
        store_get!(self.GetGUID(key) -> GUID)
    }
    fn GetStringLength(&self, key: *const GUID) -> Result<u32> {
        store_get!(self.GetStringLength(key) -> u32)
    }
    fn GetString(&self, key: *const GUID, value: PWSTR, size: u32, length: *mut u32) -> Result<()> {
        store!(self.GetString(key, value, size, length))
    }
    fn GetAllocatedString(
        &self,
        key: *const GUID,
        value: *mut PWSTR,
        length: *mut u32,
    ) -> Result<()> {
        store!(self.GetAllocatedString(key, value, length))
    }
    fn GetBlobSize(&self, key: *const GUID) -> Result<u32> {
        store_get!(self.GetBlobSize(key) -> u32)
    }
    fn GetBlob(&self, key: *const GUID, buf: *mut u8, size: u32, used: *mut u32) -> Result<()> {
        store!(self.GetBlob(key, buf, size, used))
    }
    fn GetAllocatedBlob(&self, key: *const GUID, buf: *mut *mut u8, size: *mut u32) -> Result<()> {
        store!(self.GetAllocatedBlob(key, buf, size))
    }
    fn GetUnknown(&self, key: *const GUID, riid: *const GUID, out: *mut *mut c_void) -> Result<()> {
        store!(self.GetUnknown(key, riid, out))
    }
    fn SetItem(&self, key: *const GUID, value: *const PROPVARIANT) -> Result<()> {
        store!(self.SetItem(key, value.cast()))
    }
    fn DeleteItem(&self, key: *const GUID) -> Result<()> {
        store!(self.DeleteItem(key))
    }
    fn DeleteAllItems(&self) -> Result<()> {
        store!(self.DeleteAllItems())
    }
    fn SetUINT32(&self, key: *const GUID, value: u32) -> Result<()> {
        store!(self.SetUINT32(key, value))
    }
    fn SetUINT64(&self, key: *const GUID, value: u64) -> Result<()> {
        store!(self.SetUINT64(key, value))
    }
    fn SetDouble(&self, key: *const GUID, value: f64) -> Result<()> {
        store!(self.SetDouble(key, value))
    }
    fn SetGUID(&self, key: *const GUID, value: *const GUID) -> Result<()> {
        store!(self.SetGUID(key, value))
    }
    fn SetString(&self, key: *const GUID, value: &PCWSTR) -> Result<()> {
        store!(self.SetString(key, *value))
    }
    fn SetBlob(&self, key: *const GUID, buf: *const u8, size: u32) -> Result<()> {
        store!(self.SetBlob(key, buf, size))
    }
    fn SetUnknown(&self, key: *const GUID, value: Option<&IUnknown>) -> Result<()> {
        store!(self.SetUnknown(key, raw(value)))
    }
    fn LockStore(&self) -> Result<()> {
        store!(self.LockStore())
    }
    fn UnlockStore(&self) -> Result<()> {
        store!(self.UnlockStore())
    }
    fn GetCount(&self) -> Result<u32> {
        store_get!(self.GetCount() -> u32)
    }
    fn GetItemByIndex(&self, index: u32, key: *mut GUID, value: *mut PROPVARIANT) -> Result<()> {
        store!(self.GetItemByIndex(index, key, value.cast()))
    }
    fn CopyAllItems(&self, dest: Option<&IMFAttributes>) -> Result<()> {
        store!(self.CopyAllItems(raw(dest)))
    }
}

impl IMFActivate_Impl for Activate_Impl {
    fn ActivateObject(&self, riid: *const GUID, out: *mut *mut c_void) -> Result<()> {
        if riid.is_null() || out.is_null() {
            return Err(E_POINTER.into());
        }
        let mut source = self
            .source
            .lock()
            .map_err(|_| windows::core::Error::from(E_FAIL))?;
        if source.is_none() {
            *source = Some(Source::create()?);
        }
        let source = source.as_ref().ok_or(windows::core::Error::from(E_FAIL))?;
        unsafe { source.query(riid, out).ok() }
    }
    fn ShutdownObject(&self) -> Result<()> {
        let source = self.source.lock().ok().and_then(|mut s| s.take());
        if let Some(source) = source {
            unsafe { source.Shutdown()? };
        }
        Ok(())
    }
    fn DetachObject(&self) -> Result<()> {
        if let Ok(mut s) = self.source.lock() {
            s.take();
        }
        Ok(())
    }
}

// ---------------------------------------------------------------- COM exports

#[implement(IClassFactory)]
struct Factory;

impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(
        &self,
        outer: Option<&IUnknown>,
        riid: *const GUID,
        out: *mut *mut c_void,
    ) -> Result<()> {
        if out.is_null() || riid.is_null() {
            return Err(E_POINTER.into());
        }
        if outer.is_some() {
            return Err(CLASS_E_NOAGGREGATION.into());
        }
        // Frame Server wants IMFActivate; anything the activate object lacks (such as
        // IMFMediaSource itself) is served by a source directly.
        let activate = Activate::create()?;
        let hr = unsafe { activate.query(riid, out) };
        if hr != E_NOINTERFACE {
            return hr.ok();
        }
        let source = Source::create()?;
        unsafe { source.query(riid, out).ok() }
    }
    fn LockServer(&self, _lock: BOOL) -> Result<()> {
        Ok(())
    }
}

#[no_mangle]
pub extern "system" fn DllMain(module: HINSTANCE, reason: u32, _reserved: *mut c_void) -> BOOL {
    if reason == 1 {
        if let Ok(mut m) = MODULE.lock() {
            *m = module.0 as isize;
        }
    }
    BOOL(1)
}

#[no_mangle]
pub extern "system" fn DllCanUnloadNow() -> HRESULT {
    S_FALSE
}

#[no_mangle]
pub unsafe extern "system" fn DllGetClassObject(
    clsid: *const GUID,
    riid: *const GUID,
    out: *mut *mut c_void,
) -> HRESULT {
    if clsid.is_null() || riid.is_null() || out.is_null() {
        return E_POINTER;
    }
    if *clsid != CLSID_HOMEDROID_VCAM {
        return E_NOINTERFACE;
    }
    let factory: IClassFactory = Factory.into();
    factory.query(riid, out)
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

unsafe fn set_string(key: HKEY, name: Option<&str>, value: &str) -> Result<()> {
    let value = wide(value);
    let bytes = std::slice::from_raw_parts(value.as_ptr().cast::<u8>(), value.len() * 2);
    let name = name.map(wide);
    RegSetValueExW(
        key,
        name.as_ref().map_or(PCWSTR::null(), |n| PCWSTR(n.as_ptr())),
        0,
        REG_SZ,
        Some(bytes),
    )
    .ok()
}

/// Registers the in-process COM server under HKLM (administrator).
#[no_mangle]
pub unsafe extern "system" fn DllRegisterServer() -> HRESULT {
    let module = HMODULE(*MODULE.lock().unwrap_or_else(|e| e.into_inner()) as *mut c_void);
    let mut path = [0u16; MAX_PATH as usize];
    let n = GetModuleFileNameW(module, &mut path) as usize;
    if n == 0 {
        return E_FAIL;
    }
    let dll = String::from_utf16_lossy(&path[..n]);
    let result = (|| -> Result<()> {
        let mut key = HKEY::default();
        RegCreateKeyExW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(wide(&format!("{CLSID_KEY}\\InprocServer32")).as_ptr()),
            0,
            PCWSTR::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_WRITE,
            None,
            &mut key,
            None,
        )
        .ok()?;
        let r = set_string(key, None, &dll)
            .and_then(|_| set_string(key, Some("ThreadingModel"), "Both"));
        let _ = RegCloseKey(key);
        r
    })();
    match result {
        Ok(()) => S_OK,
        Err(e) => e.code(),
    }
}

#[no_mangle]
pub unsafe extern "system" fn DllUnregisterServer() -> HRESULT {
    RegDeleteTreeW(HKEY_LOCAL_MACHINE, PCWSTR(wide(CLSID_KEY).as_ptr())).to_hresult()
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::System::Com::{CoInitializeEx, COINIT_MULTITHREADED};

    /// Reads samples until one arrives and returns its bytes.
    unsafe fn read_frame(reader: &IMFSourceReader) -> Vec<u8> {
        for _ in 0..60 {
            let (mut sample, mut flags) = (None, 0u32);
            reader
                .ReadSample(
                    MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32,
                    0,
                    None,
                    Some(&mut flags),
                    None,
                    Some(&mut sample),
                )
                .unwrap();
            if let Some(sample) = sample {
                let buffer = sample.ConvertToContiguousBuffer().unwrap();
                let (mut ptr, mut len) = (std::ptr::null_mut(), 0);
                buffer.Lock(&mut ptr, None, Some(&mut len)).unwrap();
                let bytes = std::slice::from_raw_parts(ptr, len as usize).to_vec();
                buffer.Unlock().unwrap();
                return bytes;
            }
        }
        panic!("no sample within 60 reads");
    }

    /// Follows Frame Server's path: the class factory hands out IMFActivate, ActivateObject gives
    /// a source with the interfaces Frame Server needs, and a source reader gets the frame the
    /// companion published, as NV12 by default and as bottom-up RGB32 on request.
    #[test]
    fn frame_server_path_activates_and_streams_published_frames() {
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            MFStartup(MF_VERSION, MFSTARTUP_FULL).unwrap();
            let ring = Ring::create().unwrap();
            let (w, h) = (64, 36);
            ring.publish(&[10u8, 200, 30].repeat(w * h), w, h).unwrap();

            let factory: IClassFactory = Factory.into();
            let activate: IMFActivate = factory.CreateInstance(None::<&IUnknown>).unwrap();
            activate.SetUINT32(&MF_MT_SAMPLE_SIZE, 7).unwrap();
            assert_eq!(activate.GetUINT32(&MF_MT_SAMPLE_SIZE).unwrap(), 7);
            assert_eq!(activate.GetCount().unwrap(), 1);

            let source: IMFMediaSource = activate.ActivateObject().unwrap();
            let ex: IMFMediaSourceEx = source.cast().unwrap();
            source.cast::<IKsControl>().unwrap();
            source.cast::<IMFGetService>().unwrap();
            let attrs = ex.GetStreamAttributes(0).unwrap();
            assert_eq!(
                attrs
                    .GetUINT32(&MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES)
                    .unwrap(),
                MFFrameSourceTypes_Color.0 as u32
            );
            assert_eq!(
                attrs.GetGUID(&MF_DEVICESTREAM_STREAM_CATEGORY).unwrap(),
                PIN_VIDEO_CAPTURE
            );
            // Attributes persist, as Frame Server expects.
            ex.GetSourceAttributes()
                .unwrap()
                .SetUINT32(&MF_MT_SAMPLE_SIZE, 3)
                .unwrap();
            assert_eq!(
                ex.GetSourceAttributes()
                    .unwrap()
                    .GetUINT32(&MF_MT_SAMPLE_SIZE)
                    .unwrap(),
                3
            );

            let reader = MFCreateSourceReaderFromMediaSource(&source, None).unwrap();
            let stream = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;
            // NV12 first: BT.601 limited range of RGB (10, 200, 30) is Y 122, U 82, V 57.
            let nv12 = read_frame(&reader);
            assert_eq!(nv12.len(), NV12_BYTES);
            assert_eq!(nv12[(HEIGHT / 2) * WIDTH + WIDTH / 2], 122);
            let uv = WIDTH * HEIGHT + (HEIGHT / 4) * WIDTH + WIDTH / 2;
            assert_eq!(&nv12[uv..uv + 2], &[82, 57]);

            // RGB32 is offered second and is bottom-up: the last image row comes first.
            let rgb32 = reader.GetNativeMediaType(stream, 1).unwrap();
            assert_eq!(rgb32.GetGUID(&MF_MT_SUBTYPE).unwrap(), MFVideoFormat_RGB32);
            assert_eq!(
                rgb32.GetUINT32(&MF_MT_DEFAULT_STRIDE).unwrap() as i32,
                -((WIDTH * 4) as i32)
            );
            reader.SetCurrentMediaType(stream, None, &rgb32).unwrap();
            let mut top_red_bottom_blue = [255u8, 0, 0].repeat(w * h / 2);
            top_red_bottom_blue.extend([0u8, 0, 255].repeat(w * h / 2));
            ring.publish(&top_red_bottom_blue, w, h).unwrap();
            let mut frame = read_frame(&reader);
            for _ in 0..10 {
                if frame[..4] == [255, 0, 0, 255] {
                    break;
                }
                frame = read_frame(&reader);
            }
            assert_eq!(frame.len(), FRAME_BYTES);
            assert_eq!(
                &frame[..4],
                &[255, 0, 0, 255],
                "first row is the blue bottom"
            );
            assert_eq!(
                &frame[FRAME_BYTES - 4..],
                &[0, 0, 255, 255],
                "last row is the red top"
            );

            activate.ShutdownObject().unwrap();
            MFShutdown().unwrap();
        }
    }
}
