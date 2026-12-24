//! Asks the person at this computer before a phone's action starts a process.
//! Every dialog defaults to Deny, and anything that goes wrong (no dialog tool, a timeout, a
//! request too long to show in full) denies.

use std::time::{Duration, Instant};

const TITLE: &str = "Homedroid Desktop";
const TIMEOUT: Duration = Duration::from_secs(60);
/// The longest request a dialog shows. Longer ones are refused rather than cut, so nothing
/// runs that was not on screen.
const MAX_SHOWN: usize = 1000;

/// One line with nothing hidden: line breaks, tabs, control characters, bidi overrides and
/// other invisible characters are spelled out instead of being dropped or obeyed.
fn visible(s: &str) -> String {
    let mut out = String::new();
    for c in s.chars() {
        let invisible = c.is_control()
            || (c.is_whitespace() && c != ' ')
            || matches!(c,
                '\u{ad}' | '\u{34f}' | '\u{61c}' | '\u{115f}' | '\u{1160}' | '\u{180e}'
                | '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2060}'..='\u{206f}'
                | '\u{2800}' | '\u{3164}' | '\u{feff}' | '\u{ffa0}' | '\u{e0000}'..='\u{e007f}');
        match c {
            '\n' => out.push('⏎'),
            '\t' => out.push('⇥'),
            _ if invisible => out.extend(c.escape_unicode()),
            _ => out.push(c),
        }
    }
    out
}

/// The dialog text: which phone asks, and what it wants to run; None if it can't be shown whole.
/// The first line is fixed, so the phone's text can't make a dialog tool read it as rich text
/// or as an option.
pub fn message(phone: &str, what: &str) -> Option<String> {
    let phone = visible(phone.trim()).chars().take(60).collect::<String>();
    let phone = if phone.is_empty() {
        "your paired phone".into()
    } else {
        phone
    };
    let what = visible(what);
    (what.chars().count() <= MAX_SHOWN).then(|| {
        format!(
            "A paired phone wants to run something on this computer.\nPhone: {phone}\n\n{what}\n\nAllow it?"
        )
    })
}

/// True only if the person chose Allow within [TIMEOUT].
pub fn ask(phone: &str, what: &str) -> bool {
    let Some(text) = message(phone, what) else {
        return false;
    };
    let asked = Instant::now();
    show(&text) && asked.elapsed() < TIMEOUT
}

#[cfg(windows)]
fn show(text: &str) -> bool {
    use windows::{
        core::PCWSTR,
        Win32::UI::WindowsAndMessaging::{
            MessageBoxW, IDOK, MB_DEFBUTTON2, MB_ICONWARNING, MB_OKCANCEL, MB_SETFOREGROUND,
            MB_TOPMOST,
        },
    };
    // OK/Cancel rather than Yes/No: Yes/No answer to the bare Y and N keys, so someone typing
    // when the dialog appears could allow it.
    let text = format!("{text}\n\nOK allows it; Cancel denies it.");
    let wide = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
    let (text, title) = (wide(&text), wide(TITLE));
    let answer = unsafe {
        MessageBoxW(
            None,
            PCWSTR(text.as_ptr()),
            PCWSTR(title.as_ptr()),
            MB_OKCANCEL | MB_ICONWARNING | MB_DEFBUTTON2 | MB_TOPMOST | MB_SETFOREGROUND,
        )
    };
    answer == IDOK
}

#[cfg(target_os = "macos")]
fn show(text: &str) -> bool {
    // The text goes in as an argument, never into the script itself.
    std::process::Command::new("osascript")
        .args([
            "-e",
            "on run argv",
            "-e",
            "display dialog (item 1 of argv) with title (item 2 of argv) buttons {\"Deny\", \"Allow\"} default button \"Deny\" cancel button \"Deny\" with icon caution giving up after 60",
            "-e",
            "if gave up of result then return \"\"",
            "-e",
            "return button returned of result",
            "-e",
            "end run",
            text,
            TITLE,
        ])
        .output()
        .map(|o| o.status.success() && String::from_utf8_lossy(&o.stdout).trim() == "Allow")
        .unwrap_or(false)
}

#[cfg(all(unix, not(target_os = "macos")))]
fn show(text: &str) -> bool {
    use std::process::Command;
    // zenity and kdialog both expand backslash escapes (`\n`, and in zenity `\74` for `<`).
    let escaped = text.replace('\\', "\\\\");
    // zenity also reads Pango markup.
    let markup = escaped
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;");
    let mut zenity = Command::new("zenity");
    zenity.args([
        "--question",
        "--title",
        TITLE,
        "--text",
        &markup,
        "--ok-label=Allow",
        "--cancel-label=Deny",
        "--default-cancel",
        "--timeout=60",
    ]);
    if let Some((ok, _)) = run_dialog(zenity) {
        return ok;
    }
    // kdialog's yes/no boxes default to Yes and have no option to change that, so offer a list
    // with Deny preselected: Enter denies, and Allow has to be picked.
    let mut kdialog = Command::new("kdialog");
    kdialog.args([
        "--title",
        TITLE,
        "--radiolist",
        &escaped,
        "deny",
        "Deny",
        "on",
        "allow",
        "Allow",
        "off",
    ]);
    run_dialog(kdialog).is_some_and(|(ok, chosen)| ok && chosen.trim() == "allow")
}

/// Runs a dialog tool, closing it after [TIMEOUT]: (exited successfully, its output), or None
/// if the tool isn't installed.
#[cfg(all(unix, not(target_os = "macos")))]
fn run_dialog(mut command: std::process::Command) -> Option<(bool, String)> {
    let mut child = match command.stdout(std::process::Stdio::piped()).spawn() {
        Ok(c) => c,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return None,
        Err(_) => return Some((false, String::new())),
    };
    let started = Instant::now();
    while matches!(child.try_wait(), Ok(None)) {
        if started.elapsed() >= TIMEOUT {
            let _ = child.kill();
            break;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    Some(match child.wait_with_output() {
        Ok(o) => (
            o.status.success(),
            String::from_utf8_lossy(&o.stdout).into_owned(),
        ),
        Err(_) => (false, String::new()),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn message_names_the_phone_and_hides_nothing() {
        let m = message("Redmi K20 Pro", "calc.exe\r\n& evil\u{202e}txt.exe").unwrap();
        assert!(m.starts_with("A paired phone wants to run something on this computer.\n"));
        assert!(m.contains("\nPhone: Redmi K20 Pro\n"), "{m}");
        // A second command stays visibly on its own, and nothing reorders the text.
        assert!(m.contains("calc.exe\\u{d}⏎& evil\\u{202e}txt.exe"), "{m}");
        assert!(message(" ", "x")
            .unwrap()
            .contains("Phone: your paired phone\n"));
        let spoof = message("-x\n\nAllowed by you", "y").unwrap();
        assert!(spoof.contains("Phone: -x⏎⏎Allowed by you\n"), "{spoof}");
    }

    #[test]
    fn a_request_too_long_to_show_whole_is_refused() {
        assert!(message("p", &"a".repeat(MAX_SHOWN)).is_some());
        assert!(message("p", &"a".repeat(MAX_SHOWN + 1)).is_none());
        // No dialog is opened for it.
        assert!(!ask("p", &format!("echo{}; rm x", " ".repeat(2000))));
    }
}
