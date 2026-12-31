//! Zero-dependency persistent policy store for Windows & Linux BlockBuddy daemon.
//! Stores schedules, focus timers, Muse grants, and config in a clean line-oriented
//! file so it requires 0 external serialization crates and < 100 KB memory.

use blockbuddy_core::adult_blocklist::{extract_host, matches_domain_set, AdultBlocklist};
use blockbuddy_core::crypto::MuseCrypto;
use blockbuddy_core::schedule::is_schedule_active;
use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone)]
pub struct Schedule {
    pub id: String,
    pub name: String,
    pub start_minute: i32,
    pub end_minute: i32,
    pub days_mask: u8,
    pub blocked_apps: Vec<String>,
    pub blocked_domains: Vec<String>,
    pub enabled: bool,
}

#[derive(Debug, Clone)]
pub struct FocusTimer {
    pub id: String,
    pub name: String,
    pub end_epoch_sec: i64,
    pub blocked_apps: Vec<String>,
    pub blocked_domains: Vec<String>,
}

#[derive(Debug, Clone)]
pub struct UnlockGrant {
    pub target: String,
    pub target_type: String, // "APP" or "DOMAIN"
    pub granted_by: String,
    pub reason: String,
    pub expires_at_sec: i64,
}

#[derive(Debug, Clone)]
pub struct PendingChallenge {
    pub code: String,
    pub target: String,
    pub target_type: String,
    pub expires_at_sec: i64,
}

pub struct PolicyState {
    pub blocklist: AdultBlocklist,
    pub crypto: MuseCrypto,
    pub shared_secret_hex: String,
    pub max_unlock_minutes: i32,
    pub daily_unlock_limit: i32,
    pub unlocks_used_today: i32,
    pub unlock_day_stamp: i64,
    pub apps_blocked: u64,
    pub sites_blocked: u64,
    pub schedules: Vec<Schedule>,
    pub timers: Vec<FocusTimer>,
    pub grants: Vec<UnlockGrant>,
    pub pending_challenge: Option<PendingChallenge>,
    pub storage_path: PathBuf,
}

pub fn now_epoch_sec() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// Returns (iso_weekday 1..=7, minute_of_day 0..=1439) in UTC/local-offset approximation.
pub fn current_day_and_minute(epoch_sec: i64) -> (u8, i32) {
    let days_since_epoch = epoch_sec.div_euclid(86_400);
    // 1970-01-01 was Thursday (ISO day 4)
    let iso_day = ((days_since_epoch + 3).rem_euclid(7) + 1) as u8;
    let minute = (epoch_sec.rem_euclid(86_400) / 60) as i32;
    (iso_day, minute)
}

pub fn default_storage_path() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Ok(appdata) = std::env::var("APPDATA") {
            return PathBuf::from(appdata).join("BlockBuddy").join("policy.db");
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        #[cfg(target_os = "macos")]
        {
            return PathBuf::from(home)
                .join("Library/Application Support/BlockBuddy/desktop_policy.db");
        }
        #[cfg(not(target_os = "macos"))]
        {
            return PathBuf::from(home).join(".config/blockbuddy/policy.db");
        }
    }
    PathBuf::from("blockbuddy_policy.db")
}

impl PolicyState {
    pub fn load_or_create(storage_path: PathBuf) -> Self {
        let mut state = Self {
            blocklist: AdultBlocklist::embedded(),
            crypto: MuseCrypto::new(),
            shared_secret_hex: MuseCrypto::generate_secret_hex(32),
            max_unlock_minutes: 30,
            daily_unlock_limit: 5,
            unlocks_used_today: 0,
            unlock_day_stamp: now_epoch_sec() / 86_400,
            apps_blocked: 0,
            sites_blocked: 0,
            schedules: Vec::new(),
            timers: Vec::new(),
            grants: Vec::new(),
            pending_challenge: None,
            storage_path,
        };
        state.load_from_disk();
        state.save_to_disk();
        state
    }

    fn load_from_disk(&mut self) {
        let Ok(content) = fs::read_to_string(&self.storage_path) else {
            return;
        };
        for line in content.lines() {
            let parts: Vec<&str> = line.split('\t').collect();
            if parts.is_empty() {
                continue;
            }
            match parts[0] {
                "SECRET" if parts.len() >= 2 && parts[1].len() >= 32 => {
                    self.shared_secret_hex = parts[1].to_string();
                }
                "LIMITS" if parts.len() >= 3 => {
                    if let Ok(m) = parts[1].parse() {
                        self.max_unlock_minutes = m;
                    }
                    if let Ok(d) = parts[2].parse() {
                        self.daily_unlock_limit = d;
                    }
                }
                "STATS" if parts.len() >= 3 => {
                    self.apps_blocked = parts[1].parse().unwrap_or(0);
                    self.sites_blocked = parts[2].parse().unwrap_or(0);
                }
                "SCHED" if parts.len() >= 9 => {
                    self.schedules.push(Schedule {
                        id: parts[1].to_string(),
                        name: parts[2].to_string(),
                        start_minute: parts[3].parse().unwrap_or(480),
                        end_minute: parts[4].parse().unwrap_or(1380),
                        days_mask: parts[5].parse().unwrap_or(127),
                        blocked_apps: split_csv(parts[6]),
                        blocked_domains: split_csv(parts[7]),
                        enabled: parts[8] == "1",
                    });
                }
                "TIMER" if parts.len() >= 6 => {
                    let end: i64 = parts[3].parse().unwrap_or(0);
                    if end > now_epoch_sec() {
                        self.timers.push(FocusTimer {
                            id: parts[1].to_string(),
                            name: parts[2].to_string(),
                            end_epoch_sec: end,
                            blocked_apps: split_csv(parts[4]),
                            blocked_domains: split_csv(parts[5]),
                        });
                    }
                }
                "GRANT" if parts.len() >= 6 => {
                    let exp: i64 = parts[5].parse().unwrap_or(0);
                    if exp > now_epoch_sec() {
                        self.grants.push(UnlockGrant {
                            target: parts[1].to_string(),
                            target_type: parts[2].to_string(),
                            granted_by: parts[3].to_string(),
                            reason: parts[4].to_string(),
                            expires_at_sec: exp,
                        });
                    }
                }
                _ => {}
            }
        }
    }

    pub fn save_to_disk(&self) {
        if let Some(parent) = self.storage_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let mut out = String::new();
        out.push_str(&format!("SECRET\t{}\n", self.shared_secret_hex));
        out.push_str(&format!(
            "LIMITS\t{}\t{}\n",
            self.max_unlock_minutes, self.daily_unlock_limit
        ));
        out.push_str(&format!("STATS\t{}\t{}\n", self.apps_blocked, self.sites_blocked));
        for s in &self.schedules {
            out.push_str(&format!(
                "SCHED\t{}\t{}\t{}\t{}\t{}\t{}\t{}\t{}\n",
                clean_field(&s.id),
                clean_field(&s.name),
                s.start_minute,
                s.end_minute,
                s.days_mask,
                s.blocked_apps.join(","),
                s.blocked_domains.join(","),
                if s.enabled { "1" } else { "0" }
            ));
        }
        let now = now_epoch_sec();
        for t in &self.timers {
            if t.end_epoch_sec > now {
                out.push_str(&format!(
                    "TIMER\t{}\t{}\t{}\t{}\t{}\n",
                    clean_field(&t.id),
                    clean_field(&t.name),
                    t.end_epoch_sec,
                    t.blocked_apps.join(","),
                    t.blocked_domains.join(",")
                ));
            }
        }
        for g in &self.grants {
            if g.expires_at_sec > now {
                out.push_str(&format!(
                    "GRANT\t{}\t{}\t{}\t{}\t{}\n",
                    clean_field(&g.target),
                    clean_field(&g.target_type),
                    clean_field(&g.granted_by),
                    clean_field(&g.reason),
                    g.expires_at_sec
                ));
            }
        }
        let _ = fs::write(&self.storage_path, out);
    }

    pub fn prune_expired(&mut self) {
        let now = now_epoch_sec();
        self.timers.retain(|t| t.end_epoch_sec > now);
        self.grants.retain(|g| g.expires_at_sec > now);
        let today = now / 86_400;
        if today != self.unlock_day_stamp {
            self.unlock_day_stamp = today;
            self.unlocks_used_today = 0;
        }
    }

    pub fn remaining_daily_unlocks(&mut self) -> i32 {
        self.prune_expired();
        (self.daily_unlock_limit - self.unlocks_used_today).max(0)
    }

    pub fn is_any_lock_active(&self) -> bool {
        let now = now_epoch_sec();
        if self.timers.iter().any(|t| t.end_epoch_sec > now) {
            return true;
        }
        let (iso_day, minute) = current_day_and_minute(now);
        self.schedules.iter().any(|s| {
            is_schedule_active(
                s.enabled,
                s.start_minute,
                s.end_minute,
                s.days_mask,
                iso_day,
                minute,
            )
        })
    }

    pub fn active_blocked_apps(&self) -> HashSet<String> {
        let now = now_epoch_sec();
        let (iso_day, minute) = current_day_and_minute(now);
        let mut apps = HashSet::new();

        for t in &self.timers {
            if t.end_epoch_sec > now {
                for a in &t.blocked_apps {
                    apps.insert(a.to_ascii_lowercase());
                }
            }
        }
        for s in &self.schedules {
            if is_schedule_active(
                s.enabled,
                s.start_minute,
                s.end_minute,
                s.days_mask,
                iso_day,
                minute,
            ) {
                for a in &s.blocked_apps {
                    apps.insert(a.to_ascii_lowercase());
                }
            }
        }

        // Remove targets that have an active Muse grant
        for g in &self.grants {
            if g.expires_at_sec > now && g.target_type == "APP" {
                apps.remove(&g.target.to_ascii_lowercase());
            }
        }
        apps
    }

    pub fn active_blocked_domains(&self) -> Vec<String> {
        let now = now_epoch_sec();
        let (iso_day, minute) = current_day_and_minute(now);
        let mut domains = HashSet::new();

        for t in &self.timers {
            if t.end_epoch_sec > now {
                for d in &t.blocked_domains {
                    let h = extract_host(d);
                    if !h.is_empty() {
                        domains.insert(h);
                    }
                }
            }
        }
        for s in &self.schedules {
            if is_schedule_active(
                s.enabled,
                s.start_minute,
                s.end_minute,
                s.days_mask,
                iso_day,
                minute,
            ) {
                for d in &s.blocked_domains {
                    let h = extract_host(d);
                    if !h.is_empty() {
                        domains.insert(h);
                    }
                }
            }
        }

        let granted_domains: HashSet<String> = self
            .grants
            .iter()
            .filter(|g| g.expires_at_sec > now && g.target_type == "DOMAIN")
            .map(|g| extract_host(&g.target))
            .collect();

        domains
            .into_iter()
            .filter(|d| !matches_domain_set(d, &granted_domains))
            .collect()
    }

    pub fn start_focus_timer(
        &mut self,
        name: String,
        duration_minutes: i32,
        apps: Vec<String>,
        domains: Vec<String>,
    ) -> FocusTimer {
        self.prune_expired();
        let mins = duration_minutes.clamp(1, 720);
        let now = now_epoch_sec();
        let timer = FocusTimer {
            id: format!("t-{}", now),
            name: if name.trim().is_empty() {
                format!("Focus Sprint ({mins}m)")
            } else {
                name
            },
            end_epoch_sec: now + (mins as i64) * 60,
            blocked_apps: apps,
            blocked_domains: domains,
        };
        self.timers.push(timer.clone());
        self.save_to_disk();
        timer
    }

    pub fn grant_muse_unlock(
        &mut self,
        target: &str,
        target_type: &str,
        duration_minutes: i32,
        granted_by: &str,
        reason: &str,
    ) -> Result<UnlockGrant, String> {
        self.prune_expired();
        let clean = target.trim();
        let ttype = if target_type.eq_ignore_ascii_case("APP") {
            "APP"
        } else {
            "DOMAIN"
        };

        // Hard-reject Always-On Safe Browsing targets
        if (ttype == "DOMAIN" && self.blocklist.is_adult_url(clean))
            || (ttype == "APP" && self.blocklist.is_adult_app(clean))
        {
            return Err(
                "Always-On Safe Browsing targets can never be unlocked, even with Muse."
                    .to_string(),
            );
        }

        if duration_minutes < 1 || duration_minutes > self.max_unlock_minutes {
            return Err(format!(
                "Duration must be between 1 and {} minutes.",
                self.max_unlock_minutes
            ));
        }

        if self.remaining_daily_unlocks() <= 0 {
            return Err(format!(
                "Daily Muse unlock budget ({}/day) exhausted.",
                self.daily_unlock_limit
            ));
        }

        let norm_target = if ttype == "DOMAIN" {
            extract_host(clean)
        } else {
            clean.to_ascii_lowercase()
        };

        let grant = UnlockGrant {
            target: norm_target,
            target_type: ttype.to_string(),
            granted_by: granted_by.to_string(),
            reason: reason.to_string(),
            expires_at_sec: now_epoch_sec() + (duration_minutes as i64) * 60,
        };
        self.grants.push(grant.clone());
        self.unlocks_used_today += 1;
        self.pending_challenge = None;
        self.save_to_disk();
        Ok(grant)
    }
}

fn split_csv(s: &str) -> Vec<String> {
    s.split(',')
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
        .collect()
}

fn clean_field(s: &str) -> String {
    s.replace(['\t', '\n', '\r'], " ")
}
