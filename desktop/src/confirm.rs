//! Asks the person at this computer before a phone's action starts a process.
//! Every dialog defaults to Deny, and anything that goes wrong (no dialog tool, a timeout) denies.

/// The dialog text: which phone asks, and what it wants to run.
pub fn message(phone: &str, what: &str) -> String {
    let phone = if phone.trim().is_empty() {
        "Your paired phone"
    } else {
        phone.trim()
    };
    let mut what: String = what.chars().filter(|c| !c.is_control()).collect();
    if what.chars().count() > 400 {
        what = what.chars().take(400).collect::<String>() + "…";
    }
    format!("{phone} wants to run this on this computer:\n\n{what}\n\nAllow it?")
}

/// True only if the person chose Allow.
pub fn ask(phone: &str, what: &str) -> bool {
    show(&message(phone, what))
}

const TITLE: &str = "Homedroid Desktop";

#[cfg(windows)]
fn show(text: &str) -> bool {
    use windows::{
        core::PCWSTR,
        Win32::UI::WindowsAndMessaging::{
            MessageBoxW, IDYES, MB_DEFBUTTON2, MB_ICONWARNING, MB_SETFOREGROUND, MB_TOPMOST,
            MB_YESNO,
        },
    };
    let wide = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
    let (text, title) = (wide(text), wide(TITLE));
    let answer = unsafe {
        MessageBoxW(
            None,
            PCWSTR(text.as_ptr()),
            PCWSTR(title.as_ptr()),
            MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_TOPMOST | MB_SETFOREGROUND,
        )
    };
    answer == IDYES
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
    // zenity reads Pango markup, so the text is escaped for it.
    let markup = text
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;");
    let zenity = Command::new("zenity")
        .args([
            "--question",
            "--title",
            TITLE,
            "--text",
            &markup,
            "--ok-label=Allow",
            "--cancel-label=Deny",
            "--default-cancel",
            "--timeout=60",
        ])
        .status();
    if let Ok(s) = zenity {
        return s.success();
    }
    Command::new("kdialog")
        .args([
            "--title",
            TITLE,
            "--warningyesno",
            text,
            "--yes-label",
            "Allow",
            "--no-label",
            "Deny",
        ])
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn message_names_the_phone_and_cleans_the_command() {
        let m = message("Redmi K20 Pro", "calc.exe\r\n& evil");
        assert!(m.starts_with("Redmi K20 Pro wants to run this on this computer:"));
        assert!(m.contains("calc.exe& evil"), "{m}");
        assert!(message(" ", "x").starts_with("Your paired phone wants"));
        let long = message("p", &"a".repeat(1000));
        assert!(long.contains(&format!("{}…", "a".repeat(400))));
        assert!(!long.contains(&"a".repeat(401)));
    }
}
