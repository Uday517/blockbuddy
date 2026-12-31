//! Cross-platform `/etc/hosts` blocklist generator & marker-delimited updater.
//! Supports macOS, Linux (`/etc/hosts`), and Windows (`C:\Windows\System32\drivers\etc\hosts`).

use std::collections::BTreeSet;

pub const MARKER_START: &str = "# >>> BLOCKBUDDY START (Managed automatically — do not edit)";
pub const MARKER_END: &str = "# <<< BLOCKBUDDY END";

/// Generates a deterministic, sorted `/etc/hosts` block section for IPv4 (0.0.0.0) and IPv6 (::).
pub fn generate_hosts_section(domains: &[String]) -> String {
    let mut unique = BTreeSet::new();
    for d in domains {
        let clean = d
            .trim()
            .to_ascii_lowercase()
            .trim_start_matches("www.")
            .to_string();
        if !clean.is_empty() && clean.contains('.') && !clean.contains(char::is_whitespace) {
            unique.insert(clean);
        }
    }

    if unique.is_empty() {
        return String::new();
    }

    let mut out = String::with_capacity(unique.len() * 64 + 128);
    out.push_str(MARKER_START);
    out.push('\n');
    for domain in &unique {
        out.push_str("0.0.0.0 ");
        out.push_str(domain);
        out.push('\n');
        out.push_str("0.0.0.0 www.");
        out.push_str(domain);
        out.push('\n');
        out.push_str(":: ");
        out.push_str(domain);
        out.push('\n');
        out.push_str(":: www.");
        out.push_str(domain);
        out.push('\n');
    }
    out.push_str(MARKER_END);
    out.push('\n');
    out
}

/// Replaces any existing BlockBuddy section inside `existing_hosts` with `new_section`.
pub fn merge_hosts_content(existing_hosts: &str, new_section: &str) -> String {
    let mut result = String::with_capacity(existing_hosts.len() + new_section.len() + 32);
    let mut inside_block = false;

    for line in existing_hosts.lines() {
        if line.trim() == MARKER_START {
            inside_block = true;
            continue;
        }
        if line.trim() == MARKER_END {
            inside_block = false;
            continue;
        }
        if !inside_block {
            result.push_str(line);
            result.push('\n');
        }
    }

    while result.ends_with("\n\n") {
        result.pop();
    }

    if !new_section.is_empty() {
        if !result.is_empty() && !result.ends_with('\n') {
            result.push('\n');
        }
        result.push('\n');
        result.push_str(new_section);
    }

    result
}
