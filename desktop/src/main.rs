//! BlockBuddy Desktop (Windows & Linux) — Ultra-low-RAM (~2–4 MB) CLI + Background Shield Daemon.

mod http_server;
mod os_shield;
mod state;

use crate::state::{default_storage_path, PolicyState};
use blockbuddy_core::muse::{evaluate_socratic, MuseReply};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let cmd = args.first().map(|s| s.as_str()).unwrap_or("help");

    let state = Arc::new(Mutex::new(PolicyState::load_or_create(default_storage_path())));

    match cmd {
        "daemon" => {
            let port: u16 = args
                .windows(2)
                .find(|w| w[0] == "--port")
                .and_then(|w| w[1].parse().ok())
                .unwrap_or(48271);

            // Background lightweight app-enforcement thread (sleeps deeply when no apps are blocked)
            let bg_state = Arc::clone(&state);
            thread::spawn(move || loop {
                let apps = {
                    let mut st = bg_state.lock().unwrap_or_else(|e| e.into_inner());
                    st.prune_expired();
                    st.active_blocked_apps()
                };
                if apps.is_empty() {
                    thread::sleep(Duration::from_secs(5));
                } else {
                    let killed = os_shield::enforce_blocked_apps(&apps);
                    if killed > 0 {
                        let mut st = bg_state.lock().unwrap_or_else(|e| e.into_inner());
                        st.apps_blocked += killed;
                        st.save_to_disk();
                    }
                    thread::sleep(Duration::from_secs(2));
                }
            });

            if let Err(e) = http_server::serve(state, port) {
                eprintln!("Error: {e}");
                std::process::exit(1);
            }
        }

        "status" => {
            let mut st = state.lock().unwrap();
            st.prune_expired();
            println!("BlockBuddy Desktop ({} • Rust Core)", std::env::consts::OS);
            println!("  Safe Browsing 24/7:  ACTIVE ({} embedded domains)", st.blocklist.domains().len());
            println!("  Active Focus Lock:   {}", if st.is_any_lock_active() { "YES" } else { "NO" });
            println!("  Blocked Domains Now: {:?}", st.active_blocked_domains());
            println!("  Blocked Apps Now:    {:?}", st.active_blocked_apps());
            println!("  Daily Muse Unlocks:  {} remaining", st.remaining_daily_unlocks());
            println!("  Shared Secret (API): {}", st.shared_secret_hex);
        }

        "focus" => {
            let mins: i32 = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(25);
            let domains = arg_csv(&args, "--domains");
            let apps = arg_csv(&args, "--apps");
            let mut st = state.lock().unwrap();
            let t = st.start_focus_timer(format!("Focus ({mins}m)"), mins, apps, domains);
            println!("Started tamper-locked Focus Timer '{}' for {} min.", t.name, mins);
            match os_shield::sync_hosts_file(&st, true) {
                Ok(n) => println!("Synced {n} domains to OS hosts file."),
                Err(e) => println!("Note: {e}"),
            }
        }

        "unlock" => {
            let target = args.get(1).cloned().unwrap_or_default();
            if target.is_empty() {
                eprintln!("Usage: blockbuddy unlock <domain_or_app> --reason \"<urgent task + minutes>\"");
                std::process::exit(1);
            }
            let reason = args
                .windows(2)
                .find(|w| w[0] == "--reason")
                .map(|w| w[1].clone())
                .unwrap_or_default();
            let mut st = state.lock().unwrap();
            match evaluate_socratic(&target, &[reason], st.max_unlock_minutes) {
                MuseReply::Approved {
                    reply_text,
                    duration_minutes,
                    summary_reason,
                } => match st.grant_muse_unlock(&target, "DOMAIN", duration_minutes, "CLI Muse", &summary_reason) {
                    Ok(_) => {
                        println!("Muse: {reply_text}");
                        let _ = os_shield::sync_hosts_file(&st, true);
                    }
                    Err(e) => eprintln!("Rejected: {e}"),
                },
                MuseReply::Denied { reply_text, .. } | MuseReply::KeepTalking { reply_text } => {
                    println!("Muse: {reply_text}");
                }
            }
        }

        "sync-hosts" => {
            let st = state.lock().unwrap();
            match os_shield::sync_hosts_file(&st, true) {
                Ok(n) => println!("Synced {n} domains to {} + flushed DNS cache.", os_shield::hosts_file_path().display()),
                Err(e) => {
                    eprintln!("Error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "install-service" => match os_shield::install_background_service() {
            Ok(msg) => println!("{msg}"),
            Err(e) => {
                eprintln!("Error: {e}");
                std::process::exit(1);
            }
        },

        _ => {
            println!("BlockBuddy Desktop (Windows & Linux) — Zero-Dependency Rust Shield");
            println!();
            println!("Usage:");
            println!("  blockbuddy daemon [--port 48271]                         Start background shield + local web UI");
            println!("  blockbuddy status                                        Show Safe Browsing, locks, and Muse secret");
            println!("  blockbuddy focus <mins> [--domains a,b] [--apps x,y]     Start tamper-locked Focus Timer");
            println!("  blockbuddy unlock <target> --reason \"...\"                Request temporary Muse unlock");
            println!("  blockbuddy sync-hosts                                    Apply Safe Browsing + active locks to OS hosts");
            println!("  blockbuddy install-service                               Install systemd (Linux) or Scheduled Task (Windows)");
        }
    }
}

fn arg_csv(args: &[String], flag: &str) -> Vec<String> {
    args.windows(2)
        .find(|w| w[0] == flag)
        .map(|w| {
            w[1].split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default()
}
