//! C-ABI FFI surface for `blockbuddy-core`.
//! Consumed by Swift (macOS), Kotlin/JNI (Android), and C/C++/C# (Windows/Linux).

use crate::adult_blocklist::{extract_host, matches_domain_set, AdultBlocklist};
use crate::crypto::MuseCrypto;
use crate::hosts::{generate_hosts_section, merge_hosts_content};
use crate::muse::{
    build_prompt_for_muse, evaluate_socratic, extract_approved_minutes, generate_challenge_code,
    is_jailbreak_attempt, MuseReply,
};
use crate::schedule::is_schedule_active;

use std::collections::HashSet;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;

pub struct BlockBuddyCoreHandle {
    pub blocklist: AdultBlocklist,
    pub crypto: MuseCrypto,
}

unsafe fn cstr_to_str<'a>(ptr: *const c_char) -> &'a str {
    if ptr.is_null() {
        return "";
    }
    CStr::from_ptr(ptr).to_str().unwrap_or("")
}

fn string_to_c(s: String) -> *mut c_char {
    CString::new(s)
        .unwrap_or_else(|_| CString::new("").unwrap())
        .into_raw()
}

fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out
}

#[no_mangle]
pub extern "C" fn bb_core_new() -> *mut BlockBuddyCoreHandle {
    let handle = BlockBuddyCoreHandle {
        blocklist: AdultBlocklist::embedded(),
        crypto: MuseCrypto::new(),
    };
    Box::into_raw(Box::new(handle))
}

#[no_mangle]
pub unsafe extern "C" fn bb_core_free(handle: *mut BlockBuddyCoreHandle) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

#[no_mangle]
pub unsafe extern "C" fn bb_string_free(s: *mut c_char) {
    if !s.is_null() {
        drop(CString::from_raw(s));
    }
}

#[no_mangle]
pub unsafe extern "C" fn bb_is_adult_domain(
    handle: *const BlockBuddyCoreHandle,
    raw_domain: *const c_char,
) -> bool {
    if handle.is_null() {
        return false;
    }
    (*handle).blocklist.is_adult_domain(cstr_to_str(raw_domain))
}

#[no_mangle]
pub unsafe extern "C" fn bb_is_adult_url(
    handle: *const BlockBuddyCoreHandle,
    raw_url: *const c_char,
) -> bool {
    if handle.is_null() {
        return false;
    }
    (*handle).blocklist.is_adult_url(cstr_to_str(raw_url))
}

#[no_mangle]
pub unsafe extern "C" fn bb_is_adult_app(
    handle: *const BlockBuddyCoreHandle,
    bundle_or_name: *const c_char,
) -> bool {
    if handle.is_null() {
        return false;
    }
    (*handle)
        .blocklist
        .is_adult_app(cstr_to_str(bundle_or_name))
}

#[no_mangle]
pub unsafe extern "C" fn bb_extract_host(raw_input: *const c_char) -> *mut c_char {
    string_to_c(extract_host(cstr_to_str(raw_input)))
}

/// Checks if `host` matches any newline-separated domain in `domains_newline_sep`.
#[no_mangle]
pub unsafe extern "C" fn bb_matches_domain_list(
    host: *const c_char,
    domains_newline_sep: *const c_char,
) -> bool {
    let h = extract_host(cstr_to_str(host));
    let set: HashSet<String> = cstr_to_str(domains_newline_sep)
        .lines()
        .map(|l| l.trim().to_ascii_lowercase())
        .filter(|l| !l.is_empty())
        .collect();
    matches_domain_set(&h, &set)
}

#[no_mangle]
pub extern "C" fn bb_is_schedule_active(
    enabled: bool,
    start_minute_of_day: i32,
    end_minute_of_day: i32,
    days_mask: u8,
    today_iso: u8,
    current_minute: i32,
) -> bool {
    is_schedule_active(
        enabled,
        start_minute_of_day,
        end_minute_of_day,
        days_mask,
        today_iso,
        current_minute,
    )
}

#[no_mangle]
pub extern "C" fn bb_muse_generate_secret(num_bytes: usize) -> *mut c_char {
    string_to_c(MuseCrypto::generate_secret_hex(num_bytes.clamp(16, 64)))
}

#[no_mangle]
pub unsafe extern "C" fn bb_muse_sign(
    secret_hex: *const c_char,
    target: *const c_char,
    duration_minutes: i32,
    timestamp_sec: i64,
    nonce: *const c_char,
) -> *mut c_char {
    string_to_c(MuseCrypto::sign(
        cstr_to_str(secret_hex),
        cstr_to_str(target),
        duration_minutes,
        timestamp_sec,
        cstr_to_str(nonce),
    ))
}

/// Returns: 0 = Valid, 1 = InvalidSignature, 2 = ExpiredTimestamp, 3 = ReplayedNonce.
#[no_mangle]
pub unsafe extern "C" fn bb_muse_verify(
    handle: *const BlockBuddyCoreHandle,
    secret_hex: *const c_char,
    target: *const c_char,
    duration_minutes: i32,
    timestamp_sec: i64,
    nonce: *const c_char,
    signature_hex: *const c_char,
    now_epoch_sec: i64,
) -> i32 {
    if handle.is_null() {
        return 1;
    }
    (*handle).crypto.verify(
        cstr_to_str(secret_hex),
        cstr_to_str(target),
        duration_minutes,
        timestamp_sec,
        cstr_to_str(nonce),
        cstr_to_str(signature_hex),
        now_epoch_sec,
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn bb_muse_is_jailbreak(text: *const c_char) -> bool {
    is_jailbreak_attempt(cstr_to_str(text))
}

/// Evaluates user messages (separated by `\u{001E}` record separator) with the built-in Socratic Muse engine.
/// Returns a JSON object: `{"status":"keep_talking"|"denied"|"approved","reply":"...","duration_minutes":0,"cooldown_seconds":0,"summary":"..."}`.
#[no_mangle]
pub unsafe extern "C" fn bb_muse_evaluate_socratic_json(
    target: *const c_char,
    user_messages_rs_sep: *const c_char,
    max_unlock_minutes: i32,
) -> *mut c_char {
    let tgt = cstr_to_str(target);
    let raw_msgs = cstr_to_str(user_messages_rs_sep);
    let messages: Vec<String> = if raw_msgs.is_empty() {
        Vec::new()
    } else {
        raw_msgs.split('\u{001E}').map(|s| s.to_string()).collect()
    };

    let reply = evaluate_socratic(tgt, &messages, max_unlock_minutes);
    let json = match reply {
        MuseReply::KeepTalking { reply_text } => format!(
            "{{\"status\":\"keep_talking\",\"reply\":\"{}\",\"duration_minutes\":0,\"cooldown_seconds\":0,\"summary\":\"\"}}",
            escape_json(&reply_text)
        ),
        MuseReply::Denied {
            reply_text,
            cooldown_seconds,
        } => format!(
            "{{\"status\":\"denied\",\"reply\":\"{}\",\"duration_minutes\":0,\"cooldown_seconds\":{},\"summary\":\"\"}}",
            escape_json(&reply_text),
            cooldown_seconds
        ),
        MuseReply::Approved {
            reply_text,
            duration_minutes,
            summary_reason,
        } => format!(
            "{{\"status\":\"approved\",\"reply\":\"{}\",\"duration_minutes\":{},\"cooldown_seconds\":0,\"summary\":\"{}\"}}",
            escape_json(&reply_text),
            duration_minutes,
            escape_json(&summary_reason)
        ),
    };
    string_to_c(json)
}

#[no_mangle]
pub extern "C" fn bb_muse_generate_challenge_code() -> *mut c_char {
    string_to_c(generate_challenge_code())
}

#[no_mangle]
pub unsafe extern "C" fn bb_muse_build_prompt(
    target: *const c_char,
    lock_context: *const c_char,
    challenge_code: *const c_char,
    max_minutes: i32,
) -> *mut c_char {
    string_to_c(build_prompt_for_muse(
        cstr_to_str(target),
        cstr_to_str(lock_context),
        cstr_to_str(challenge_code),
        max_minutes,
    ))
}

/// Returns approved minutes (1..=max_minutes) or 0 if not approved.
#[no_mangle]
pub unsafe extern "C" fn bb_muse_extract_verdict_minutes(
    text: *const c_char,
    expected_code: *const c_char,
    max_minutes: i32,
) -> i32 {
    extract_approved_minutes(cstr_to_str(text), cstr_to_str(expected_code), max_minutes)
        .unwrap_or(0)
}

/// Generates a merged `/etc/hosts` file combining `existing_hosts`, the embedded Safe Browsing domains
/// (when `include_safe_browsing` is true), and `extra_domains_newline_sep`.
#[no_mangle]
pub unsafe extern "C" fn bb_hosts_merge(
    handle: *const BlockBuddyCoreHandle,
    existing_hosts: *const c_char,
    extra_domains_newline_sep: *const c_char,
    include_safe_browsing: bool,
) -> *mut c_char {
    let mut domains: Vec<String> = Vec::new();
    if include_safe_browsing && !handle.is_null() {
        domains.extend((*handle).blocklist.domains().iter().cloned());
    }
    for line in cstr_to_str(extra_domains_newline_sep).lines() {
        let t = line.trim();
        if !t.is_empty() {
            domains.push(t.to_string());
        }
    }
    let section = generate_hosts_section(&domains);
    string_to_c(merge_hosts_content(cstr_to_str(existing_hosts), &section))
}

#[no_mangle]
pub unsafe extern "C" fn bb_safe_browsing_domain_count(handle: *const BlockBuddyCoreHandle) -> usize {
    if handle.is_null() {
        return 0;
    }
    (*handle).blocklist.domains().len()
}
