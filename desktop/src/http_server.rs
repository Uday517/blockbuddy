//! Zero-dependency, 0% idle-CPU HTTP/JSON server + embedded dark-mode dashboard
//! bound strictly to `127.0.0.1:48271` (100% protocol-compatible with Android & macOS).

use crate::os_shield;
use crate::state::{now_epoch_sec, PolicyState};
use blockbuddy_core::crypto::VerificationStatus;
use blockbuddy_core::muse::{
    build_prompt_for_muse, evaluate_socratic, extract_approved_minutes, generate_challenge_code,
    MuseReply,
};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};

const DASHBOARD_HTML: &str = include_str!("dashboard.html");

pub fn serve(state: Arc<Mutex<PolicyState>>, port: u16) -> Result<(), String> {
    let addr = format!("127.0.0.1:{port}");
    let listener = TcpListener::bind(&addr)
        .map_err(|e| format!("Failed to bind {addr}: {e}"))?;
    println!("BlockBuddy Dashboard & Muse API listening on http://{addr}");

    for stream in listener.incoming().flatten() {
        handle_client(stream, &state);
    }
    Ok(())
}

fn handle_client(mut stream: TcpStream, state: &Arc<Mutex<PolicyState>>) {
    let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(3)));
    let mut buf = [0u8; 16_384];
    let n = match stream.read(&mut buf) {
        Ok(n) if n > 0 => n,
        _ => return,
    };
    let req = String::from_utf8_lossy(&buf[..n]);
    let mut split = req.splitn(2, "\r\n\r\n");
    let head = split.next().unwrap_or("");
    let body = split.next().unwrap_or("");

    let mut first_line = head.lines().next().unwrap_or("").split_whitespace();
    let method = first_line.next().unwrap_or("GET");
    let path = first_line
        .next()
        .unwrap_or("/")
        .split('?')
        .next()
        .unwrap_or("/");

    if method == "GET" && path == "/" {
        write_response(&mut stream, 200, "text/html; charset=utf-8", DASHBOARD_HTML);
        return;
    }

    let (code, json) = route_api(method, path, body, state);
    write_response(&mut stream, code, "application/json; charset=utf-8", &json);
}

fn route_api(method: &str, path: &str, body: &str, state: &Arc<Mutex<PolicyState>>) -> (u16, String) {
    let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
    st.prune_expired();

    match (method, path) {
        ("GET", "/v1/status") => {
            let platform = std::env::consts::OS;
            let active = st.is_any_lock_active();
            let sb_count = st.blocklist.domains().len();
            let rem = st.remaining_daily_unlocks();
            let active_domains = st.active_blocked_domains();
            let active_apps: Vec<String> = st.active_blocked_apps().into_iter().collect();

            let timers_json: Vec<String> = st
                .timers
                .iter()
                .map(|t| {
                    format!(
                        "{{\"id\":\"{}\",\"name\":\"{}\",\"end_epoch_sec\":{}}}",
                        esc(&t.id),
                        esc(&t.name),
                        t.end_epoch_sec
                    )
                })
                .collect();

            let grants_json: Vec<String> = st
                .grants
                .iter()
                .map(|g| {
                    format!(
                        "{{\"target\":\"{}\",\"target_type\":\"{}\",\"granted_by\":\"{}\",\"expires_at_sec\":{}}}",
                        esc(&g.target),
                        esc(&g.target_type),
                        esc(&g.granted_by),
                        g.expires_at_sec
                    )
                })
                .collect();

            let json = format!(
                "{{\"app\":\"BlockBuddy\",\"platform\":\"{} (Rust Core)\",\"permanent_safe_browsing_active\":true,\
                 \"safe_browsing_domains\":{},\"any_lock_active\":{},\"remaining_daily_unlocks\":{},\
                 \"shared_secret_hex\":\"{}\",\"apps_blocked\":{},\"sites_blocked\":{},\
                 \"active_blocked_domains\":[{}],\"active_blocked_apps\":[{}],\
                 \"active_timers\":[{}],\"active_grants\":[{}]}}",
                esc(platform),
                sb_count,
                active,
                rem,
                esc(&st.shared_secret_hex),
                st.apps_blocked,
                st.sites_blocked,
                active_domains
                    .iter()
                    .map(|d| format!("\"{}\"", esc(d)))
                    .collect::<Vec<_>>()
                    .join(","),
                active_apps
                    .iter()
                    .map(|a| format!("\"{}\"", esc(a)))
                    .collect::<Vec<_>>()
                    .join(","),
                timers_json.join(","),
                grants_json.join(",")
            );
            (200, json)
        }

        ("POST", "/v1/focus") => {
            let name = json_str(body, "name").unwrap_or_else(|| "Focus Sprint".to_string());
            let duration = json_i64(body, "duration_minutes").unwrap_or(25) as i32;
            let domains = json_csv_or_list(body, "domains");
            let apps = json_csv_or_list(body, "apps");
            let timer = st.start_focus_timer(name, duration, apps, domains);
            let _ = os_shield::sync_hosts_file(&st, true);
            (
                200,
                format!(
                    "{{\"locked\":true,\"timer_id\":\"{}\",\"end_epoch_sec\":{}}}",
                    esc(&timer.id),
                    timer.end_epoch_sec
                ),
            )
        }

        ("POST", "/v1/unlock") => {
            let target = json_str(body, "target").unwrap_or_default();
            let target_type = json_str(body, "target_type").unwrap_or_else(|| "DOMAIN".to_string());
            let duration = json_i64(body, "duration_minutes").unwrap_or(0) as i32;
            let ts = json_i64(body, "timestamp").unwrap_or(0);
            let nonce = json_str(body, "nonce").unwrap_or_default();
            let sig = json_str(body, "signature").unwrap_or_default();
            let reason = json_str(body, "reason").unwrap_or_else(|| "Muse HTTP API".to_string());
            let assistant = json_str(body, "assistant_name").unwrap_or_else(|| "Muse".to_string());

            let status = st.crypto.verify(
                &st.shared_secret_hex,
                &target,
                duration,
                ts,
                &nonce,
                &sig,
                now_epoch_sec(),
            );
            if status != VerificationStatus::Valid {
                return (
                    403,
                    format!(
                        "{{\"approved\":false,\"code\":\"{:?}\",\"message\":\"HMAC verification failed\"}}",
                        status
                    ),
                );
            }

            match st.grant_muse_unlock(&target, &target_type, duration, &assistant, &reason) {
                Ok(g) => {
                    let _ = os_shield::sync_hosts_file(&st, true);
                    (
                        200,
                        format!(
                            "{{\"approved\":true,\"target\":\"{}\",\"expires_at_sec\":{}}}",
                            esc(&g.target),
                            g.expires_at_sec
                        ),
                    )
                }
                Err(msg) => (403, format!("{{\"approved\":false,\"message\":\"{}\"}}", esc(&msg))),
            }
        }

        ("POST", "/v1/muse/chat") => {
            let target = json_str(body, "target").unwrap_or_else(|| "x.com".to_string());
            let target_type = json_str(body, "target_type").unwrap_or_else(|| "DOMAIN".to_string());
            let msg = json_str(body, "message").unwrap_or_default();
            let reply = evaluate_socratic(&target, &[msg.clone()], st.max_unlock_minutes);
            match reply {
                MuseReply::KeepTalking { reply_text } => (
                    200,
                    format!(
                        "{{\"status\":\"keep_talking\",\"reply\":\"{}\"}}",
                        esc(&reply_text)
                    ),
                ),
                MuseReply::Denied {
                    reply_text,
                    cooldown_seconds,
                } => (
                    200,
                    format!(
                        "{{\"status\":\"denied\",\"reply\":\"{}\",\"cooldown_seconds\":{}}}",
                        esc(&reply_text),
                        cooldown_seconds
                    ),
                ),
                MuseReply::Approved {
                    reply_text,
                    duration_minutes,
                    summary_reason,
                } => match st.grant_muse_unlock(
                    &target,
                    &target_type,
                    duration_minutes,
                    "Built-in Muse (Rust)",
                    &summary_reason,
                ) {
                    Ok(g) => {
                        let _ = os_shield::sync_hosts_file(&st, true);
                        (
                            200,
                            format!(
                                "{{\"status\":\"approved\",\"reply\":\"{}\",\"duration_minutes\":{},\"expires_at_sec\":{}}}",
                                esc(&reply_text),
                                duration_minutes,
                                g.expires_at_sec
                            ),
                        )
                    }
                    Err(e) => (
                        403,
                        format!("{{\"status\":\"denied\",\"reply\":\"{}\"}}", esc(&e)),
                    ),
                },
            }
        }

        ("POST", "/v1/muse/challenge") => {
            let target = json_str(body, "target").unwrap_or_else(|| "x.com".to_string());
            let target_type = json_str(body, "target_type").unwrap_or_else(|| "DOMAIN".to_string());
            let code = generate_challenge_code();
            let prompt = build_prompt_for_muse(&target, "Active Lock", &code, st.max_unlock_minutes);
            st.pending_challenge = Some(crate::state::PendingChallenge {
                code: code.clone(),
                target,
                target_type,
                expires_at_sec: now_epoch_sec() + 600,
            });
            (
                200,
                format!(
                    "{{\"code\":\"{}\",\"prompt\":\"{}\"}}",
                    esc(&code),
                    esc(&prompt)
                ),
            )
        }

        ("POST", "/v1/muse/verdict") => {
            let text = json_str(body, "verdict").unwrap_or_default();
            let Some(ch) = st.pending_challenge.clone() else {
                return (
                    400,
                    "{\"approved\":false,\"message\":\"No active challenge. Generate a BB-XXXX code first.\"}".to_string(),
                );
            };
            if ch.expires_at_sec <= now_epoch_sec() {
                st.pending_challenge = None;
                return (
                    400,
                    "{\"approved\":false,\"message\":\"Challenge expired. Generate a new code.\"}".to_string(),
                );
            }
            let Some(mins) = extract_approved_minutes(&text, &ch.code, st.max_unlock_minutes) else {
                return (
                    403,
                    format!(
                        "{{\"approved\":false,\"message\":\"No valid verdict found for {}.\"}}",
                        esc(&ch.code)
                    ),
                );
            };
            match st.grant_muse_unlock(
                &ch.target,
                &ch.target_type,
                mins,
                &format!("Muse Challenge ({})", ch.code),
                "Approved via Muse verdict",
            ) {
                Ok(g) => {
                    let _ = os_shield::sync_hosts_file(&st, true);
                    (
                        200,
                        format!(
                            "{{\"approved\":true,\"target\":\"{}\",\"duration_minutes\":{},\"expires_at_sec\":{}}}",
                            esc(&g.target),
                            mins,
                            g.expires_at_sec
                        ),
                    )
                }
                Err(e) => (403, format!("{{\"approved\":false,\"message\":\"{}\"}}", esc(&e))),
            }
        }

        ("POST", "/v1/hosts/sync") => match os_shield::sync_hosts_file(&st, true) {
            Ok(n) => (
                200,
                format!("{{\"ok\":true,\"domains_blocked\":{n}}}"),
            ),
            Err(e) => (
                500,
                format!("{{\"ok\":false,\"message\":\"{}\"}}", esc(&e)),
            ),
        },

        _ => (
            404,
            "{\"error\":\"Not found. Endpoints: GET /, GET /v1/status, POST /v1/focus, POST /v1/unlock, POST /v1/muse/chat, POST /v1/muse/challenge, POST /v1/muse/verdict, POST /v1/hosts/sync\"}".to_string(),
        ),
    }
}

fn write_response(stream: &mut TcpStream, code: u16, content_type: &str, body: &str) {
    let status = match code {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        _ => "Error",
    };
    let resp = format!(
        "HTTP/1.1 {code} {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {}\r\n\
         Connection: close\r\n\r\n{body}",
        body.len()
    );
    let _ = stream.write_all(resp.as_bytes());
}

fn esc(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            _ => out.push(c),
        }
    }
    out
}

/// Minimal zero-dependency JSON field extractors for flat API request bodies.
fn json_str(body: &str, key: &str) -> Option<String> {
    let needle = format!("\"{key}\"");
    let pos = body.find(&needle)?;
    let rest = &body[pos + needle.len()..];
    let colon = rest.find(':')?;
    let after = rest[colon + 1..].trim_start();
    if !after.starts_with('"') {
        return None;
    }
    let mut out = String::new();
    let mut chars = after[1..].chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            if let Some(next) = chars.next() {
                match next {
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    other => out.push(other),
                }
            }
        } else if c == '"' {
            return Some(out);
        } else {
            out.push(c);
        }
    }
    None
}

fn json_i64(body: &str, key: &str) -> Option<i64> {
    let needle = format!("\"{key}\"");
    let pos = body.find(&needle)?;
    let rest = &body[pos + needle.len()..];
    let colon = rest.find(':')?;
    let after = rest[colon + 1..].trim_start();
    let digits: String = after
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '-')
        .collect();
    digits.parse().ok()
}

fn json_csv_or_list(body: &str, key: &str) -> Vec<String> {
    if let Some(s) = json_str(body, key) {
        return s
            .split(',')
            .map(|x| x.trim().to_string())
            .filter(|x| !x.is_empty())
            .collect();
    }
    Vec::new()
}
