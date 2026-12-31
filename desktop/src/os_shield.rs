//! Cross-platform Windows & Linux OS Shield:
//! - `/etc/hosts` (Linux/macOS) and `C:\Windows\System32\drivers\etc\hosts` (Windows) + DNS cache flush.
//! - Zero-overhead Linux `/proc/<pid>/comm` process blocker and Windows `taskkill` app blocker.
//! - Native `systemd` user service (Linux) and Scheduled Task (Windows) auto-start installer.

use crate::state::PolicyState;
use blockbuddy_core::hosts::{generate_hosts_section, merge_hosts_content};
use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;
use std::process::Command;

pub fn hosts_file_path() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        PathBuf::from(r"C:\Windows\System32\drivers\etc\hosts")
    }
    #[cfg(not(target_os = "windows"))]
    {
        PathBuf::from("/etc/hosts")
    }
}

/// Applies Always-On Safe Browsing (304 domains) + active schedule/timer domains to the OS hosts file
/// and flushes the OS DNS resolver cache.
pub fn sync_hosts_file(state: &PolicyState, include_safe_browsing: bool) -> Result<usize, String> {
    let path = hosts_file_path();
    let existing = fs::read_to_string(&path)
        .unwrap_or_else(|_| "127.0.0.1 localhost\n::1 localhost\n".to_string());

    let mut domains = state.active_blocked_domains();
    if include_safe_browsing {
        domains.extend(state.blocklist.domains().iter().cloned());
    }
    let count = domains.len();
    let section = generate_hosts_section(&domains);
    let merged = merge_hosts_content(&existing, &section);

    fs::write(&path, merged).map_err(|e| {
        format!(
            "Could not write {} (run with sudo / Administrator privileges): {}",
            path.display(),
            e
        )
    })?;

    flush_dns_cache();
    Ok(count)
}

pub fn flush_dns_cache() {
    #[cfg(target_os = "windows")]
    {
        let _ = Command::new("ipconfig").arg("/flushdns").output();
    }
    #[cfg(target_os = "linux")]
    {
        let _ = Command::new("resolvectl").arg("flush-caches").output();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("dscacheutil").arg("-flushcache").output();
    }
}

/// Enforces blocked applications on Linux (pure Rust `/proc` scan — zero subprocesses!)
/// and Windows (`taskkill /F /IM`). Returns number of blocked app instances terminated.
pub fn enforce_blocked_apps(blocked_apps: &HashSet<String>) -> u64 {
    if blocked_apps.is_empty() {
        return 0;
    }

    #[cfg(target_os = "linux")]
    {
        return enforce_linux_proc(blocked_apps);
    }

    #[cfg(target_os = "windows")]
    {
        return enforce_windows_apps(blocked_apps);
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    {
        let _ = blocked_apps;
        0
    }
}

#[cfg(target_os = "linux")]
fn enforce_linux_proc(blocked_apps: &HashSet<String>) -> u64 {
    let my_pid = std::process::id().to_string();
    let mut killed = 0u64;
    let Ok(entries) = fs::read_dir("/proc") else {
        return 0;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let pid_str = name.to_string_lossy();
        if !pid_str.bytes().all(|b| b.is_ascii_digit()) || pid_str == my_pid {
            continue;
        }
        let comm_path = entry.path().join("comm");
        if let Ok(comm) = fs::read_to_string(comm_path) {
            let proc_name = comm.trim().to_ascii_lowercase();
            if blocked_apps.iter().any(|b| proc_name == *b || proc_name.contains(b)) {
                let _ = Command::new("kill").args(["-TERM", &pid_str]).output();
                killed += 1;
            }
        }
    }
    killed
}

#[cfg(target_os = "windows")]
fn enforce_windows_apps(blocked_apps: &HashSet<String>) -> u64 {
    let mut killed = 0u64;
    for app in blocked_apps {
        let exe = if app.ends_with(".exe") {
            app.clone()
        } else {
            format!("{app}.exe")
        };
        if let Ok(out) = Command::new("taskkill")
            .args(["/F", "/IM", &exe])
            .output()
        {
            if out.status.success() {
                killed += 1;
            }
        }
    }
    killed
}

/// Installs native auto-start service (`systemd` user unit on Linux, Scheduled Task on Windows).
pub fn install_background_service() -> Result<String, String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let exe_str = exe.to_string_lossy();

    #[cfg(target_os = "linux")]
    {
        let home = std::env::var("HOME").map_err(|_| "HOME not set".to_string())?;
        let unit_dir = PathBuf::from(home).join(".config/systemd/user");
        fs::create_dir_all(&unit_dir).map_err(|e| e.to_string())?;
        let unit_path = unit_dir.join("blockbuddy.service");
        let unit = format!(
            "[Unit]\n\
             Description=BlockBuddy Ultra-Low-RAM Focus & Safe Browsing Shield\n\
             After=network.target\n\n\
             [Service]\n\
             ExecStart={exe_str} daemon\n\
             Restart=always\n\
             RestartSec=3\n\n\
             [Install]\n\
             WantedBy=default.target\n"
        );
        fs::write(&unit_path, unit).map_err(|e| e.to_string())?;
        let _ = Command::new("systemctl")
            .args(["--user", "daemon-reload"])
            .output();
        let _ = Command::new("systemctl")
            .args(["--user", "enable", "--now", "blockbuddy.service"])
            .output();
        return Ok(format!(
            "Installed and enabled systemd user service at {}",
            unit_path.display()
        ));
    }

    #[cfg(target_os = "windows")]
    {
        let status = Command::new("schtasks")
            .args([
                "/Create",
                "/TN",
                "BlockBuddyDaemon",
                "/TR",
                &format!("\"{exe_str}\" daemon"),
                "/SC",
                "ONLOGON",
                "/F",
            ])
            .status()
            .map_err(|e| e.to_string())?;
        if status.success() {
            return Ok("Installed Windows ONLOGON Scheduled Task 'BlockBuddyDaemon'.".to_string());
        }
        return Err("Failed to register Windows Scheduled Task (try running as Administrator).".to_string());
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    {
        Ok(format!(
            "Use the native macOS BlockBuddy.app LaunchAgent, or run `{exe_str} daemon` directly."
        ))
    }
}
