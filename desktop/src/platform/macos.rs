//! macOS input through CoreGraphics events (needs the Accessibility permission).
//! Pads are shared by all computers and written with PC shortcuts, so [`mac_chord`] turns them
//! into their Mac equivalents (Ctrl+C copies, Meta+L locks).
use crate::{
    actions::{Input, Key},
    http::invalid,
};
use std::{
    ffi::c_void,
    io::{self, Read},
    process::Command,
};

#[repr(C)]
#[derive(Clone, Copy)]
struct CGPoint {
    x: f64,
    y: f64,
}

#[link(name = "CoreGraphics", kind = "framework")]
#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CGEventCreate(source: *const c_void) -> *mut c_void;
    fn CGEventCreateKeyboardEvent(source: *const c_void, key: u16, down: bool) -> *mut c_void;
    fn CGEventCreateMouseEvent(
        source: *const c_void,
        kind: u32,
        at: CGPoint,
        button: u32,
    ) -> *mut c_void;
    fn CGEventCreateScrollWheelEvent2(
        source: *const c_void,
        units: u32,
        count: u32,
        w1: i32,
        w2: i32,
        w3: i32,
    ) -> *mut c_void;
    fn CGEventGetLocation(event: *const c_void) -> CGPoint;
    fn CGEventSetFlags(event: *mut c_void, flags: u64);
    fn CGEventKeyboardSetUnicodeString(event: *mut c_void, len: usize, text: *const u16);
    fn CGEventPost(tap: u32, event: *mut c_void);
    fn CFRelease(object: *const c_void);
}

#[link(name = "AppKit", kind = "framework")]
extern "C" {}
#[link(name = "objc")]
extern "C" {
    fn objc_getClass(name: *const std::ffi::c_char) -> *mut c_void;
    fn sel_registerName(name: *const std::ffi::c_char) -> *mut c_void;
    fn objc_msgSend();
    fn objc_autoreleasePoolPush() -> *mut c_void;
    fn objc_autoreleasePoolPop(pool: *mut c_void);
}

const HID_TAP: u32 = 0;
const SHIFT: u64 = 0x20000;
const CTRL: u64 = 0x40000;
const ALT: u64 = 0x80000;
const CMD: u64 = 0x100000;

pub fn random_token() -> io::Result<String> {
    let mut b = [0u8; 32];
    std::fs::File::open("/dev/urandom")?.read_exact(&mut b)?;
    Ok(b.iter().map(|b| format!("{b:02x}")).collect())
}

pub fn input() -> io::Result<Box<dyn Input>> {
    Ok(Box::new(Mac))
}

struct Mac;

fn post(event: *mut c_void, flags: Option<u64>) -> io::Result<()> {
    if event.is_null() {
        return Err(invalid(
            "CoreGraphics refused the event (grant Accessibility permission)",
        ));
    }
    unsafe {
        if let Some(f) = flags {
            CGEventSetFlags(event, f);
        }
        CGEventPost(HID_TAP, event);
        CFRelease(event);
    }
    Ok(())
}

fn code(k: Key) -> io::Result<(u16, u64)> {
    use Key::*;
    Ok(match k {
        Ctrl => (59, CTRL),
        Shift => (56, SHIFT),
        Alt => (58, ALT),
        Meta => (55, CMD),
        Enter => (36, 0),
        Tab => (48, 0),
        Escape => (53, 0),
        Space => (49, 0),
        Backspace => (51, 0),
        Delete => (117, 0),
        Up => (126, 0),
        Down => (125, 0),
        Left => (123, 0),
        Right => (124, 0),
        Home => (115, 0),
        End => (119, 0),
        PageUp => (116, 0),
        PageDown => (121, 0),
        F(n) => (
            *[
                122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111, 105, 107, 113, 106, 64, 79,
                80, 90,
            ]
            .get(n as usize - 1)
            .ok_or_else(|| invalid("macOS keyboards have no F21-F24"))?,
            0,
        ),
        PrintScreen => return Err(invalid("printscreen is not a macOS key")),
        Media(_) => return Err(invalid("media keys are handled separately")),
        Char(c) => {
            // Shifted US symbols live on the key of their unshifted partner.
            let shifted = "!@#$%^&*()_+{}|:\"<>?~";
            let (lower, shift) = match shifted.find(c) {
                Some(i) => ("1234567890-=[]\\;',./`".as_bytes()[i] as char, true),
                None => (c.to_ascii_lowercase(), c.is_ascii_uppercase()),
            };
            let ansi: &[(char, u16)] = &[
                ('a', 0),
                ('s', 1),
                ('d', 2),
                ('f', 3),
                ('h', 4),
                ('g', 5),
                ('z', 6),
                ('x', 7),
                ('c', 8),
                ('v', 9),
                ('b', 11),
                ('q', 12),
                ('w', 13),
                ('e', 14),
                ('r', 15),
                ('y', 16),
                ('t', 17),
                ('1', 18),
                ('2', 19),
                ('3', 20),
                ('4', 21),
                ('6', 22),
                ('5', 23),
                ('=', 24),
                ('9', 25),
                ('7', 26),
                ('-', 27),
                ('8', 28),
                ('0', 29),
                (']', 30),
                ('o', 31),
                ('u', 32),
                ('[', 33),
                ('i', 34),
                ('p', 35),
                ('l', 37),
                ('j', 38),
                ('\'', 39),
                ('k', 40),
                (';', 41),
                ('\\', 42),
                (',', 43),
                ('/', 44),
                ('n', 45),
                ('m', 46),
                ('.', 47),
                ('`', 50),
            ];
            let (_, vk) = ansi
                .iter()
                .find(|(ch, _)| *ch == lower)
                .ok_or_else(|| invalid("character is not on the macOS ANSI layout; use text"))?;
            (*vk, if shift { SHIFT } else { 0 })
        }
    })
}

/// Maps a PC shortcut to the Mac one. Explicit Meta (Cmd) chords stay as they are, apart from
/// the Windows-key ones.
pub(crate) fn mac_chord(keys: &[Key]) -> Vec<Key> {
    use Key::*;
    let has = |k: Key| keys.contains(&k);
    let is = |want: &[Key]| keys.len() == want.len() && want.iter().all(|k| keys.contains(k));
    if is(&[PrintScreen]) {
        return vec![Meta, Shift, Char('3')];
    }
    if is(&[Meta]) {
        return vec![Meta, Space]; // Start menu → Spotlight
    }
    if is(&[Meta, Char('l')]) || is(&[Meta, Char('L')]) {
        return vec![Ctrl, Meta, Char('q')]; // lock screen
    }
    if is(&[Meta, Char('d')]) {
        return vec![F(11)]; // show desktop
    }
    if is(&[Alt, F(4)]) {
        return vec![Meta, Char('q')];
    }
    if is(&[Alt, Tab]) || is(&[Alt, Shift, Tab]) {
        return keys
            .iter()
            .map(|&k| if k == Alt { Meta } else { k })
            .collect();
    }
    if !has(Ctrl) || has(Meta) || has(Tab) {
        return keys.to_vec(); // Ctrl+Tab switches tabs on the Mac too
    }
    // Word-wise moves and deletes use Option on the Mac, everything else Cmd.
    let word = [Left, Right, Backspace, Delete].iter().any(|&k| has(k));
    keys.iter()
        .map(|&k| match k {
            Ctrl if word => Alt,
            Ctrl => Meta,
            k => k,
        })
        .collect()
}

fn script(source: &str) -> io::Result<()> {
    let status = Command::new("osascript").args(["-e", source]).status()?;
    if status.success() {
        Ok(())
    } else {
        Err(invalid("osascript failed"))
    }
}

/// Presses a hardware media key (NX_KEYTYPE_*), so whichever app owns "Now Playing" reacts
/// and the volume HUD shows, like the keys on a Mac keyboard.
fn media_key(nx: i64) -> io::Result<()> {
    type NewEvent = unsafe extern "C" fn(
        *mut c_void,
        *mut c_void,
        u64,
        CGPoint,
        u64,
        f64,
        i64,
        *mut c_void,
        i16,
        i64,
        i64,
    ) -> *mut c_void;
    type GetEvent = unsafe extern "C" fn(*mut c_void, *mut c_void) -> *mut c_void;
    unsafe {
        let pool = objc_autoreleasePoolPush();
        let class = objc_getClass(c"NSEvent".as_ptr());
        let new_sel = sel_registerName(
            c"otherEventWithType:location:modifierFlags:timestamp:windowNumber:context:subtype:data1:data2:"
                .as_ptr(),
        );
        let cg_sel = sel_registerName(c"CGEvent".as_ptr());
        let new: NewEvent = std::mem::transmute(objc_msgSend as unsafe extern "C" fn());
        let get: GetEvent = std::mem::transmute(objc_msgSend as unsafe extern "C" fn());
        let mut result = Ok(());
        for state in [0xa_i64, 0xb] {
            let ns = new(
                class,
                new_sel,
                14, // NSEventTypeSystemDefined
                CGPoint { x: 0.0, y: 0.0 },
                (state as u64) << 8,
                0.0,
                0,
                std::ptr::null_mut(),
                8, // NX_SUBTYPE_AUX_CONTROL_BUTTONS
                (nx << 16) | (state << 8),
                -1,
            );
            let cg = if ns.is_null() { ns } else { get(ns, cg_sel) };
            if cg.is_null() {
                result = Err(invalid("could not create a media key event"));
                break;
            }
            CGEventPost(HID_TAP, cg);
        }
        objc_autoreleasePoolPop(pool);
        result
    }
}

fn media(n: u8) -> io::Result<()> {
    match n {
        0 => media_key(16), // NX_KEYTYPE_PLAY
        1 => media_key(17), // NX_KEYTYPE_NEXT
        2 => media_key(18), // NX_KEYTYPE_PREVIOUS
        3 => script("tell application \"Music\" to if it is running then stop"),
        4 => media_key(0), // NX_KEYTYPE_SOUND_UP
        5 => media_key(1), // NX_KEYTYPE_SOUND_DOWN
        _ => media_key(7), // NX_KEYTYPE_MUTE
    }
}

impl Input for Mac {
    fn chord(&mut self, keys: &[Key]) -> io::Result<()> {
        if let [Key::Media(n)] = keys {
            return media(*n);
        }
        let keys = &mac_chord(keys)[..];
        // A lone character is typed, not pressed: that works on any layout, including the
        // dead keys (' ` " ~ ^) of US International.
        if let [Key::Char(c)] = keys {
            return self.text(&c.to_string());
        }
        let mut codes = Vec::new();
        let mut flags = 0;
        for &k in keys {
            let (vk, f) = code(k)?;
            flags |= f;
            if !codes.iter().any(|&(c, _)| c == vk) {
                codes.push((vk, f != 0));
            }
        }
        let mut pressed: Vec<u16> = Vec::new();
        let mut result = Ok(());
        let mut held = 0;
        for &(vk, modifier) in &codes {
            if modifier {
                held |= code_flag(vk);
            }
            let r = post(
                unsafe { CGEventCreateKeyboardEvent(std::ptr::null(), vk, true) },
                Some(held | if modifier { 0 } else { flags }),
            );
            match r {
                Ok(()) => pressed.push(vk),
                Err(e) => {
                    result = Err(e);
                    break;
                }
            }
        }
        let mut release = Ok(());
        for &vk in pressed.iter().rev() {
            if let Err(e) = post(
                unsafe { CGEventCreateKeyboardEvent(std::ptr::null(), vk, false) },
                Some(0),
            ) {
                release = Err(e);
            }
        }
        result.and(release)
    }

    fn text(&mut self, text: &str) -> io::Result<()> {
        for c in text.chars() {
            if c.is_control() && c != '\n' && c != '\t' {
                return Err(invalid("unsupported control character"));
            }
            let mut buf = [0u16; 2];
            let units = c.encode_utf16(&mut buf);
            for down in [true, false] {
                let ev = unsafe { CGEventCreateKeyboardEvent(std::ptr::null(), 0, down) };
                if !ev.is_null() {
                    unsafe { CGEventKeyboardSetUnicodeString(ev, units.len(), units.as_ptr()) };
                }
                post(ev, None)?;
            }
        }
        Ok(())
    }

    fn mouse(&mut self, action: &str, x: i32, y: i32, dy: i32) -> io::Result<()> {
        let here = unsafe {
            let e = CGEventCreate(std::ptr::null());
            let p = if e.is_null() {
                CGPoint { x: 0.0, y: 0.0 }
            } else {
                CGEventGetLocation(e)
            };
            if !e.is_null() {
                CFRelease(e);
            }
            p
        };
        let button = |down: u32, up: u32, b: u32| -> io::Result<()> {
            post(
                unsafe { CGEventCreateMouseEvent(std::ptr::null(), down, here, b) },
                None,
            )?;
            post(
                unsafe { CGEventCreateMouseEvent(std::ptr::null(), up, here, b) },
                None,
            )
        };
        match action {
            "move" => post(
                unsafe {
                    CGEventCreateMouseEvent(
                        std::ptr::null(),
                        5,
                        CGPoint {
                            x: f64::from(x),
                            y: f64::from(y),
                        },
                        0,
                    )
                },
                None,
            ),
            "click" => button(1, 2, 0),
            "right_click" => button(3, 4, 1),
            "scroll" => post(
                unsafe { CGEventCreateScrollWheelEvent2(std::ptr::null(), 1, 1, dy, 0, 0) },
                None,
            ),
            _ => Err(invalid("unknown mouse action")),
        }
    }
}

fn code_flag(vk: u16) -> u64 {
    match vk {
        59 => CTRL,
        56 => SHIFT,
        58 => ALT,
        _ => CMD,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Key::*;

    #[test]
    fn pc_shortcuts_become_mac_shortcuts() {
        let cases: &[(&[Key], &[Key])] = &[
            (&[Ctrl, Char('c')], &[Meta, Char('c')]),
            (&[Ctrl, Shift, Char('z')], &[Meta, Shift, Char('z')]),
            (&[Ctrl, Shift, Char('m')], &[Meta, Shift, Char('m')]),
            (&[Ctrl, Char('+')], &[Meta, Char('+')]),
            (&[Ctrl, Left], &[Alt, Left]),
            (&[Ctrl, Backspace], &[Alt, Backspace]),
            (&[Ctrl, Tab], &[Ctrl, Tab]),
            (&[Ctrl, Meta, Char('f')], &[Ctrl, Meta, Char('f')]),
            (&[Meta, Char('l')], &[Ctrl, Meta, Char('q')]),
            (&[Meta], &[Meta, Space]),
            (&[PrintScreen], &[Meta, Shift, Char('3')]),
            (&[Alt, F(4)], &[Meta, Char('q')]),
            (&[Alt, Tab], &[Meta, Tab]),
            (&[Meta, Char('c')], &[Meta, Char('c')]),
            (&[Enter], &[Enter]),
        ];
        for (pc, mac) in cases {
            assert_eq!(mac_chord(pc), *mac, "{pc:?}");
        }
    }

    #[test]
    fn every_mapped_chord_has_key_codes() {
        for pc in [
            [PrintScreen].as_slice(),
            &[Meta, Char('l')],
            &[Ctrl, Char('?')],
        ] {
            for k in mac_chord(pc) {
                assert!(code(k).is_ok(), "{k:?}");
            }
        }
        assert_eq!(code(Char('+')).unwrap(), (24, SHIFT));
        assert_eq!(code(Char('?')).unwrap(), (44, SHIFT));
        assert_eq!(code(Char('"')).unwrap(), (39, SHIFT));
        assert_eq!(code(Char('A')).unwrap(), (0, SHIFT));
        assert_eq!(code(Char('a')).unwrap(), (0, 0));
        assert!(code(Char('é')).is_err());
    }
}
