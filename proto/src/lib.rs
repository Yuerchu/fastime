//! The wire between the TSF text service (in every application process) and
//! the host (one per login session).
//!
//! Framing is a four-byte little-endian length followed by JSON. Every
//! `ClientMessage` has exactly one reply, so the text service can be a plain
//! blocking client on the application's UI thread. The structures carry no
//! `deny_unknown_fields`: an application that loaded an older DLL keeps
//! talking to a newer host across upgrades without restarting, and the host
//! negotiates down to the client's protocol version for anything in
//! [`MIN_SUPPORTED_PROTOCOL_VERSION`]..=[`PROTOCOL_VERSION`]. A version
//! outside that range is refused at `Hello` with [`ErrorCode::VersionMismatch`]
//! so the text service passes keys through rather than guessing.

pub mod codec;
mod messages;

pub use codec::{CodecError, MAX_FRAME, read_message, write_message};
pub use messages::*;

/// Oldest wire protocol the host still negotiates with in-memory TSF DLLs left
/// loaded by applications that have not restarted since an upgrade.
pub const MIN_SUPPORTED_PROTOCOL_VERSION: u32 = 1;

/// Current wire protocol version. The host negotiates capabilities per client
/// for `MIN_SUPPORTED_PROTOCOL_VERSION..=PROTOCOL_VERSION`:
///
/// 2: `Scheme::Grid`. Older (v1) clients cannot deserialize `Scheme::Grid`, so
/// the host maps it to `Scheme::Pinyin` in `Welcome` for v1 sessions.
///
/// 3: prediction. `Frame::predicting` changes which keys the text service
/// must eat while nothing is composed (Up, Down, Tab and Esc act on the
/// list), and `Dismiss` is how it says it let a key go past one. The host
/// disables prediction for v1/v2 sessions so older DLLs are never shown a
/// list they cannot reach or close.
pub const PROTOCOL_VERSION: u32 = 3;

/// The named pipe the host listens on, per Windows login session so a remote
/// desktop session and a fast-switched second user each get their own host.
/// Both ends compute it from `ProcessIdToSessionId` on their own pid.
pub fn pipe_name(session_id: u32) -> String {
    format!(r"\\.\pipe\fastime-s{session_id}")
}

/// Legacy named pipe used before the FastIME rebrand (`meridian-ime-s<id>`).
/// The host listens on this alongside [`pipe_name`] so already-running
/// applications that still have `meridian_ime_tsf-*.dll` loaded keep typing
/// after an upgrade without restarting or signing out.
pub fn legacy_pipe_name(session_id: u32) -> String {
    format!(r"\\.\pipe\meridian-ime-s{session_id}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pipe_name_is_per_session() {
        assert_eq!(pipe_name(1), r"\\.\pipe\fastime-s1");
        assert_ne!(pipe_name(1), pipe_name(2));
        assert_eq!(legacy_pipe_name(1), r"\\.\pipe\meridian-ime-s1");
        assert_ne!(legacy_pipe_name(1), pipe_name(1));
    }
}

/// The identifiers the text service registers under. They live here, in the
/// contract crate, because the DLL registers them and Meridian's settings
/// page looks them up; two copies would be two copies of a GUID.
pub mod ids {
    /// The text service's COM class.
    pub const CLSID: u128 = 0xE3D669E0_5381_4735_B334_F5620824047C;
    /// Registry spelling of [`CLSID`]: braces, uppercase.
    pub const CLSID_STR: &str = "{E3D669E0-5381-4735-B334-F5620824047C}";
    /// The zh-CN profile (pinyin).
    pub const PROFILE_PINYIN: u128 = 0x6C314C90_0F7A_4AC0_B092_9E12F3E84C05;
    /// The zh-TW profile (zhuyin).
    pub const PROFILE_ZHUYIN: u128 = 0xD4DE7406_D5C2_4020_BB1D_0DE677D559A2;
    /// The display attribute the composition is drawn with.
    pub const DISPLAY_ATTR_INPUT: u128 = 0xBAF8D134_7026_41CB_B16F_39F8ED64CCDB;
    pub const LANGID_ZH_CN: u16 = 0x0804;
    pub const LANGID_ZH_TW: u16 = 0x0404;
    pub const DISPLAY_NAME_PINYIN: &str = "FastIME";
    pub const DISPLAY_NAME_ZHUYIN: &str = "FastIME（注音）";
    /// The icon file the installer places beside the DLL.
    pub const ICON_FILE_NAME: &str = "fastime.ico";
    /// The host executable, beside the DLL.
    pub const HOST_EXE_NAME: &str = "fastime-host.exe";
}
