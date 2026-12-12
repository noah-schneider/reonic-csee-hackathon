use serde::Deserialize;

#[derive(Default, Deserialize, PartialEq)]
pub struct Media {
    pub mode: String,
    pub message: String,
    pub photos: Vec<ImportedPhoto>,
    pub attachment: Option<Attachment>,

    pub clips: Vec<Clip>,
    pub playing: String,
    pub seconds: u32,
}
#[derive(Deserialize, PartialEq)]
pub struct Attachment {
    pub name: String,
    pub preview: String,
    pub photo: String,
}
impl Media {
    pub fn can_save(&self) -> bool {
        matches!(self.mode.as_str(), "idle" | "recording" | "playing")
    }
}

#[cfg(test)]
#[derive(Clone)]
pub struct Entry {
    pub field: String,
    pub value: String,
    pub saved: String,
}

#[derive(Clone, Deserialize, PartialEq)]
pub struct ImportedPhoto {
    pub id: String,
    pub field: String,
    pub name: String,
    pub preview: String,
}
impl ImportedPhoto {
    pub fn filename(&self) -> String {
        format!("{}.jpg", self.id.trim_end_matches(".photo"))
    }
}
#[derive(Deserialize, PartialEq)]
pub struct Clip {
    #[serde(default)]
    pub created: String,
    pub id: String,
    pub duration: u32,
    /// "working", "done", "denied", "restricted", "unavailable", "failed", "none";
    /// empty where this build cannot transcribe.
    #[serde(default)]
    pub transcription: String,
    #[serde(default)]
    pub lines: Vec<Line>,
}
/// A spoken passage from a recording, timed from its start.
#[derive(Deserialize, PartialEq)]
pub struct Line {
    pub seconds: u32,
    pub text: String,
}

pub const SUPPORTED: bool = cfg!(any(target_vendor = "apple", target_family = "wasm"));
/// Apple builds can also show a local transcript in the recordings list.
pub const TRANSCRIBES: bool = cfg!(target_vendor = "apple");

pub fn supports_camera_capture() -> bool {
    #[cfg(target_family = "wasm")]
    {
        platform::supports_camera_capture()
    }
    #[cfg(not(target_family = "wasm"))]
    {
        cfg!(target_os = "ios")
    }
}

#[cfg(target_vendor = "apple")]
mod platform {
    use std::ffi::{CStr, CString, c_char};
    unsafe extern "C" {
        fn reonic_media_action(action: *const c_char, visit: *const c_char, item: *const c_char);
        fn reonic_media_snapshot() -> *mut c_char;
        fn reonic_preferred_visit() -> *mut c_char;
        fn reonic_media_free(ptr: *mut c_char);
    }
    fn take(pointer: *mut c_char) -> String {
        if pointer.is_null() {
            return String::new();
        }
        // The native bridge returns a strdup-owned UTF-8 string.
        unsafe {
            let text = CStr::from_ptr(pointer).to_string_lossy().into_owned();
            reonic_media_free(pointer);
            text
        }
    }
    pub fn action(cmd: &str, visit: &str, item: &str) {
        let strings =
            [cmd, visit, item].map(|s| CString::new(s).expect("internal media identifier"));
        unsafe {
            reonic_media_action(
                strings[0].as_ptr(),
                strings[1].as_ptr(),
                strings[2].as_ptr(),
            );
        }
    }
    pub fn snapshot() -> String {
        take(unsafe { reonic_media_snapshot() })
    }
    pub fn preferred_visit() -> String {
        take(unsafe { reonic_preferred_visit() })
    }
    pub fn preview(id: &str) -> Vec<u8> {
        std::fs::read(id).unwrap_or_default()
    }
}
#[cfg(target_family = "wasm")]
mod platform {
    use wasm_bindgen::prelude::*;
    #[wasm_bindgen(module = "/web/media.js")]
    extern "C" {
        #[wasm_bindgen(js_name=mediaAction)]
        pub fn action(cmd: &str, visit: &str, item: &str);
        #[wasm_bindgen(js_name=preferredVisit)]
        pub fn preferred_visit() -> String;
        #[wasm_bindgen(js_name=mediaSnapshot)]
        pub fn snapshot() -> String;
        #[wasm_bindgen(js_name=photoBytes)]
        pub fn preview(id: &str) -> Vec<u8>;
        #[wasm_bindgen(js_name=supportsCameraCapture)]
        pub fn supports_camera_capture() -> bool;
    }
}
#[cfg(not(any(target_vendor = "apple", target_family = "wasm")))]
mod platform {
    pub fn action(_: &str, _: &str, _: &str) {}
    pub fn preferred_visit() -> String {
        String::new()
    }
    pub fn snapshot() -> String {
        String::new()
    }
    pub fn preview(_: &str) -> Vec<u8> {
        Vec::new()
    }
}
pub use platform::{action, preferred_visit, preview};
pub fn state() -> Media {
    serde_json::from_str(&platform::snapshot()).unwrap_or_else(|_| Media {
        mode: "idle".into(),
        ..Default::default()
    })
}
