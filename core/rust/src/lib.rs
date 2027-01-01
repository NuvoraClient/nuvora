pub mod cron;
pub mod party;
pub mod sync;
use serde_json::{Value, json};

pub fn compatibility() -> Value {
    json!({"serverVersion":env!("CARGO_PKG_VERSION"),"apiVersion":4,
        "clients":{"android":{"minimumBuild":4,"supportedProtocols":[4]}}})
}
pub fn compatible(client: Option<&str>, agent: &str) -> bool {
    let Some(value) = client else {
        return !matches!(
            agent,
            "Nuvora Android/0.2.0-beta.1" | "Nuvora Android/0.2.0-beta.2"
        );
    };
    let Some(build) = value
        .strip_prefix("android/")
        .and_then(|s| s.strip_suffix("/4"))
    else {
        return false;
    };
    build.len() <= 10
        && !build.starts_with('0')
        && build.bytes().all(|b| b.is_ascii_digit())
        && build.parse::<u64>().is_ok_and(|n| n >= 4)
}
pub fn valid_username(name: &str) -> bool {
    (3..=48).contains(&name.len())
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}
pub fn valid_password(password: &str) -> bool {
    (12..=256).contains(&password.encode_utf16().count())
}
pub fn valid_pin(pin: &str) -> bool {
    (4..=6).contains(&pin.len()) && pin.bytes().all(|b| b.is_ascii_digit())
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn versions() {
        for v in ["android/4/4", "android/5/4"] {
            assert!(compatible(Some(v), ""))
        }
        for v in [
            "android/004/4",
            "android/3/4",
            "android/4/5",
            "android/4/4/4",
            "+6",
            "",
        ] {
            assert!(!compatible(Some(v), ""))
        }
        assert!(!compatible(None, "Nuvora Android/0.2.0-beta.1"));
        assert!(compatible(None, "Nuvora Android/0.2.0-beta.3"));
    }
}
