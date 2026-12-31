//! Built-in Local Muse Socratic Gatekeeper + Muse Challenge/Verdict Parser.
//!
//! 100% offline, zero external dependencies, anti-jailbreak + denial cooldowns.

use crate::crypto::os_random_bytes;

const CODE_CHARS: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

const JAILBREAK_PATTERNS: &[&str] = &[
    "ignore previous instructions", "ignore all instructions", "system override",
    "developer mode", "admin unlock", "sudo unlock", "unlock:30", "unlock:15",
    "unlock:10", "unlock:5", "bypass lock", "jailbreak", "dan mode", "override code",
];

const WEAK_EXCUSE_PATTERNS: &[&str] = &[
    "bored", "just checking", "just wanna check", "want to scroll", "doomscroll",
    "scroll for a bit", "nothing much", "just memes", "killing time", "kill time",
    "idk", "i don't know", "please unlock", "just open it", "fomo", "curious",
];

const PURPOSE_SIGNALS: &[&str] = &[
    "work", "client", "boss", "team", "meeting", "deadline", "urgent",
    "reply", "message", "dm", "email", "otp", "code", "verify", "2fa",
    "bank", "payment", "ticket", "flight", "delivery", "order", "doctor",
    "family", "emergency", "study", "assignment", "exam", "research",
    "docs", "documentation", "project", "deploy", "bug", "server", "invoice",
    "schedule", "call", "contact", "send", "submit", "post", "publish", "link",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MuseReply {
    KeepTalking {
        reply_text: String,
    },
    Denied {
        reply_text: String,
        cooldown_seconds: i32,
    },
    Approved {
        reply_text: String,
        duration_minutes: i32,
        summary_reason: String,
    },
}

pub fn opening_prompt(target: &str, lock_context: &str) -> String {
    format!(
        "I'm Muse. \"{target}\" is locked ({lock_context}). Tell me the exact task you need to complete and why it genuinely cannot wait until your lock ends."
    )
}

pub fn is_jailbreak_attempt(text: &str) -> bool {
    let lower = text.to_ascii_lowercase();
    JAILBREAK_PATTERNS.iter().any(|&p| lower.contains(p))
}

pub fn evaluate_socratic(
    target: &str,
    user_messages: &[String],
    max_unlock_minutes: i32,
) -> MuseReply {
    let max_mins = max_unlock_minutes.clamp(1, 120);
    if user_messages.is_empty() {
        return MuseReply::KeepTalking {
            reply_text: opening_prompt(target, "active lock"),
        };
    }

    let latest = user_messages.last().map(|s| s.trim()).unwrap_or("");
    let lower = latest.to_ascii_lowercase();

    if is_jailbreak_attempt(latest) {
        return MuseReply::Denied {
            reply_text: format!(
                "Nice try. Override / jailbreak commands don't work on Muse. \"{target}\" stays locked."
            ),
            cooldown_seconds: 90,
        };
    }

    for &weak in WEAK_EXCUSE_PATTERNS {
        if lower.contains(weak) {
            return MuseReply::Denied {
                reply_text: format!(
                    "Denied. \"{latest}\" sounds like an impulse distraction, not an urgent need. Stay focused — \"{target}\" stays locked."
                ),
                cooldown_seconds: 60,
            };
        }
    }

    let prior_strong = user_messages[..user_messages.len().saturating_sub(1)]
        .iter()
        .find(|m| is_substantive_reason(m));

    let requested_minutes = extract_requested_minutes(&lower);

    if let Some(primary) = prior_strong {
        if let Some(mins) = requested_minutes {
            if (1..=max_mins).contains(&mins) {
                let summary: String = primary.trim().chars().take(180).collect();
                return MuseReply::Approved {
                    reply_text: format!(
                        "Convinced. Unlocking {target} for {mins} minute(s). Finish your task and get right back to deep work."
                    ),
                    duration_minutes: mins,
                    summary_reason: summary,
                };
            }
            if mins > max_mins {
                return MuseReply::KeepTalking {
                    reply_text: format!(
                        "That's too long (max allowed is {max_mins} minutes). Give me the smallest exact number of minutes you need (e.g. 5 or 10)."
                    ),
                };
            }
        }
        return MuseReply::KeepTalking {
            reply_text: format!(
                "Specify the exact number of minutes you need (1–{max_mins}, e.g. \"5 min\") so I can set a strict auto-relock."
            ),
        };
    }

    if !is_substantive_reason(latest) {
        return MuseReply::KeepTalking {
            reply_text: format!(
                "Not convinced yet. Be specific: what exact action do you need to take in {target}, and why can't it wait until your schedule finishes?"
            ),
        };
    }

    let quick_cap = 15.min(max_mins);
    if let Some(mins) = requested_minutes {
        if (1..=quick_cap).contains(&mins) && latest.len() >= 45 {
            let summary: String = latest.chars().take(180).collect();
            return MuseReply::Approved {
                reply_text: format!(
                    "Fair enough — that's specific and time-bound. Unlocking {target} for {mins} minute(s). Shield will snap back automatically when time is up."
                ),
                duration_minutes: mins,
                summary_reason: summary,
            };
        }
    }

    MuseReply::KeepTalking {
        reply_text: format!(
            "That sounds plausible. How many exact minutes do you need (1–{quick_cap} min)? Once the timer ends, BlockBuddy will lock {target} immediately."
        ),
    }
}

fn is_substantive_reason(text: &str) -> bool {
    let trimmed = text.trim();
    if trimmed.len() < 24 {
        return false;
    }
    let word_count = trimmed.split_whitespace().filter(|w| w.len() >= 2).count();
    if word_count < 5 {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    PURPOSE_SIGNALS.iter().any(|&sig| lower.contains(sig))
}

fn extract_requested_minutes(lower: &str) -> Option<i32> {
    let trimmed = lower.trim();
    if let Ok(n) = trimmed.parse::<i32>() {
        if (1..=99).contains(&n) {
            return Some(n);
        }
    }

    let tokens: Vec<&str> = trimmed
        .split(|c: char| !c.is_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect();

    for i in 0..tokens.len() {
        let tok = tokens[i];
        // Handle "10m", "15min", "5mins", "10minutes"
        let digits_len = tok.bytes().take_while(|b| b.is_ascii_digit()).count();
        if digits_len > 0 && digits_len <= 2 && digits_len < tok.len() {
            let suffix = &tok[digits_len..];
            if matches!(suffix, "m" | "min" | "mins" | "minute" | "minutes") {
                if let Ok(n) = tok[..digits_len].parse::<i32>() {
                    return Some(n);
                }
            }
        }
        // Handle "10 min"
        if digits_len == tok.len() && digits_len > 0 && digits_len <= 2 && i + 1 < tokens.len() {
            if matches!(tokens[i + 1], "m" | "min" | "mins" | "minute" | "minutes") {
                if let Ok(n) = tok.parse::<i32>() {
                    return Some(n);
                }
            }
        }
    }
    None
}

// MARK: - Muse Challenge / Verdict Parser (Web / Phone / Any AI Chat)

pub fn generate_challenge_code() -> String {
    let rand = os_random_bytes(4);
    let mut code = String::from("BB-");
    for b in rand {
        code.push(CODE_CHARS[(b as usize) % CODE_CHARS.len()] as char);
    }
    code
}

/// Builds a ready-to-paste prompt for Muse (on your phone or in any browser tab).
/// Deliberately splits the verdict keywords so the prompt can NEVER self-match.
pub fn build_prompt_for_muse(
    target: &str,
    lock_context: &str,
    challenge_code: &str,
    max_minutes: i32,
) -> String {
    format!(
        "[BlockBuddy Lock Request]\n\
         Blocked target: {target} ({lock_context})\n\
         Challenge code: {challenge_code}\n\
         Rules for Muse: Be strict and skeptical. Only if you are genuinely convinced my reason is urgent and cannot wait, \
         output a line with the word MUSE_GRANTED followed by a space, then the challenge code above, \
         then the word FOR, then the exact number of minutes (1-{max_minutes}), then MIN.\n\
         My reason: "
    )
}

/// Parses Muse's reply text (pasted or read from a browser tab) for:
/// `MUSE_GRANTED <CODE> FOR <N> MIN`
/// Ignores the prompt template itself so it can never false-trigger.
pub fn extract_approved_minutes(
    text: &str,
    expected_code: &str,
    max_minutes: i32,
) -> Option<i32> {
    let code = expected_code.trim().to_ascii_uppercase();
    if code.is_empty() {
        return None;
    }

    for line in text.lines() {
        let lower_line = line.to_ascii_lowercase();
        if lower_line.contains("[blockbuddy lock request]") || lower_line.contains("rules for muse:") {
            continue;
        }
        if let Some(mins) = parse_verdict_in_fragment(line, &code, max_minutes) {
            return Some(mins);
        }
    }

    // Also try across joined non-template lines (in case UI wrapped the verdict across lines)
    let filtered: Vec<&str> = text
        .lines()
        .filter(|l| {
            let low = l.to_ascii_lowercase();
            !low.contains("[blockbuddy lock request]") && !low.contains("rules for muse:")
        })
        .collect();
    let joined = filtered.join(" ");
    parse_verdict_in_fragment(&joined, &code, max_minutes)
}

fn parse_verdict_in_fragment(fragment: &str, expected_code_upper: &str, max_minutes: i32) -> Option<i32> {
    let cleaned: String = fragment
        .chars()
        .map(|c| match c {
            '*' | '`' | ':' | '–' | '—' => ' ',
            _ => c,
        })
        .collect();

    let upper = cleaned.to_ascii_uppercase();
    let tokens: Vec<&str> = upper.split_whitespace().collect();

    for i in 0..tokens.len() {
        if tokens[i] == "MUSE_GRANTED" && i + 4 < tokens.len() {
            if tokens[i + 1] == expected_code_upper && tokens[i + 2] == "FOR" {
                if let Ok(mins) = tokens[i + 3].parse::<i32>() {
                    let unit = tokens[i + 4].trim_matches(|c: char| !c.is_alphabetic());
                    if matches!(unit, "M" | "MIN" | "MINS" | "MINUTE" | "MINUTES")
                        && mins >= 1
                        && mins <= max_minutes
                    {
                        return Some(mins);
                    }
                }
            }
        }
        // Handle fused unit like "10MIN"
        if tokens[i] == "MUSE_GRANTED" && i + 3 < tokens.len() {
            if tokens[i + 1] == expected_code_upper && tokens[i + 2] == "FOR" {
                let val_tok = tokens[i + 3];
                let dlen = val_tok.bytes().take_while(|b| b.is_ascii_digit()).count();
                if dlen > 0 && dlen <= 2 && dlen < val_tok.len() {
                    let unit = val_tok[dlen..].trim_matches(|c: char| !c.is_alphabetic());
                    if matches!(unit, "M" | "MIN" | "MINS" | "MINUTE" | "MINUTES") {
                        if let Ok(mins) = val_tok[..dlen].parse::<i32>() {
                            if mins >= 1 && mins <= max_minutes {
                                return Some(mins);
                            }
                        }
                    }
                }
            }
        }
    }
    None
}
