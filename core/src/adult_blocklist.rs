//! Always-on Safe Browsing / 18+ content shield.
//!
//! Embedded at compile time via `include_str!` (zero disk I/O at runtime).
//! Uses O(labels) HashSet probes + O(n) Aho-Corasick automatons.

use crate::aho_corasick::AhoCorasickMatcher;
use std::borrow::Cow;
use std::collections::HashSet;
use std::sync::OnceLock;

const EMBEDDED_ADULT_DOMAINS: &str = include_str!("../assets/adult_domains.txt");

const ADULT_TLDS: &[&str] = &[".xxx", ".porn", ".sex", ".adult", ".webcam", ".cam"];

const ADULT_DOMAIN_TOKENS: &[&str] = &[
    "pornhub", "xvideos", "xnxx", "xhamster", "redtube", "youporn",
    "spankbang", "eporner", "hqporner", "brazzers", "nhentai",
    "hentai", "rule34", "chaturbate", "stripchat", "bongacams",
    "camsoda", "myfreecams", "livejasmin", "onlyfans", "fansly",
    "porntube", "porndoe", "porntrex", "pornmd", "pornhat",
    "sexvideo", "sextube", "livecams", "camwhores", "fapello",
    "redgifs", "erome", "missav", "javhd", "javguru", "hanime",
    "motherless", "xozilla", "youjizz", "keezmovies", "extremetube",
    "mrdeepfakes", "theporndude", "desiporn", "desisex", "indianporn",
    "malluporn", "masalaseen", "bhabhiporn", "antarvasna", "fsiblog",
    "kamababa", "xmaster", "xvids", "pornvideos", "freeadult",
];

const ADULT_URL_PATTERNS: &[&str] = &[
    "/r/nsfw", "/r/porn", "/r/gonewild", "/r/hentai", "/r/rule34",
    "/r/realgirls", "/r/nsfw_gif", "/r/nudes", "/r/boobs", "/r/ass",
    "/r/milf", "/r/pawg", "/r/ecchi", "/r/lewd", "/r/onlyfans",
    "/r/indianbabes", "/r/desigonewild", "/r/cumsluts", "/r/thick",
    "/porn/", "/hentai/", "/xxx/", "/nsfw/", "/camgirls/", "/erotica/",
];

const ADULT_SEARCH_TERMS: &[&str] = &[
    "porn", "porno", "pornhub", "xvideos", "xnxx", "xhamster",
    "hentai", "rule34", "nsfw", "xxx", "nude", "nudes", "blowjob",
    "handjob", "milf", "bdsm", "camgirl", "onlyfans leak", "sex video",
    "sex videos", "desi sex", "indian porn", "jav", "redtube",
    "youporn", "spankbang", "chaturbate", "stripchat", "erome", "fapello",
];

const ADULT_APP_TOKENS: &[&str] = &[
    "pornhub", "xvideos", "xnxx", "xhamster", "hentai", "chaturbate",
    "stripchat", "onlyfans", "bongacams", "redtube", "youporn", "xxx",
];

const DEFAULT_FALLBACK_DOMAINS: &[&str] = &[
    "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com",
    "redtube.com", "youporn.com", "spankbang.com", "eporner.com",
    "onlyfans.com", "chaturbate.com", "stripchat.com", "nhentai.net",
    "rule34.xxx", "hanime.tv", "brazzers.com", "redgifs.com",
];

static DOMAIN_AUTOMATON: OnceLock<AhoCorasickMatcher> = OnceLock::new();
static URL_AUTOMATON: OnceLock<AhoCorasickMatcher> = OnceLock::new();
static APP_AUTOMATON: OnceLock<AhoCorasickMatcher> = OnceLock::new();

fn domain_automaton() -> &'static AhoCorasickMatcher {
    DOMAIN_AUTOMATON.get_or_init(|| AhoCorasickMatcher::new(ADULT_DOMAIN_TOKENS))
}

fn url_automaton() -> &'static AhoCorasickMatcher {
    URL_AUTOMATON.get_or_init(|| AhoCorasickMatcher::new(ADULT_URL_PATTERNS))
}

fn app_automaton() -> &'static AhoCorasickMatcher {
    APP_AUTOMATON.get_or_init(|| AhoCorasickMatcher::new(ADULT_APP_TOKENS))
}

pub struct AdultBlocklist {
    domains: HashSet<String>,
}

impl AdultBlocklist {
    pub fn embedded() -> Self {
        Self::from_text(EMBEDDED_ADULT_DOMAINS)
    }

    pub fn from_text(text: &str) -> Self {
        let mut domains = HashSet::with_capacity(512);
        for line in text.lines() {
            let trimmed = line.trim().to_ascii_lowercase();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            let normalized = trimmed.strip_prefix("www.").unwrap_or(&trimmed);
            domains.insert(normalized.to_string());
        }
        for &d in DEFAULT_FALLBACK_DOMAINS {
            domains.insert(d.to_string());
        }
        Self { domains }
    }

    pub fn domains(&self) -> &HashSet<String> {
        &self.domains
    }

    pub fn is_adult_domain(&self, raw_domain: &str) -> bool {
        let cleaned = fast_clean(raw_domain);
        let host = extract_host(&cleaned);
        if host.is_empty() {
            return false;
        }

        if let Some(dot) = host.rfind('.') {
            let tld = &host[dot..];
            if ADULT_TLDS.contains(&tld) {
                return true;
            }
        }

        if matches_domain_set(&host, &self.domains) {
            return true;
        }

        domain_automaton().contains_any(&host)
    }

    pub fn is_adult_url(&self, raw_url: &str) -> bool {
        let cleaned_cow = fast_clean(raw_url);
        let cleaned = cleaned_cow.trim().to_ascii_lowercase();
        if cleaned.is_empty() {
            return false;
        }

        let host = extract_host(&cleaned);
        if self.is_adult_domain(&host) {
            return true;
        }

        if cleaned.contains('/') && url_automaton().contains_any(&cleaned) {
            return true;
        }

        if is_search_query_url(&cleaned) {
            let normalized = cleaned.replace('+', " ").replace('-', " ");
            for &term in ADULT_SEARCH_TERMS {
                if contains_whole_word(&normalized, term) {
                    return true;
                }
            }
        }

        false
    }

    pub fn is_adult_app(&self, bundle_or_name: &str) -> bool {
        if bundle_or_name.is_empty() {
            return false;
        }
        app_automaton().contains_any(bundle_or_name)
    }
}

/// Zero-allocation fast path when no '%' or zero-width chars exist.
fn fast_clean(input: &str) -> Cow<'_, str> {
    let has_special = input
        .chars()
        .any(|c| c == '%' || c == '\u{200B}' || c == '\u{200C}' || c == '\u{200D}');
    if !has_special {
        return Cow::Borrowed(input);
    }

    let stripped: String = input
        .chars()
        .filter(|&c| c != '\u{200B}' && c != '\u{200C}' && c != '\u{200D}')
        .collect();

    if !stripped.contains('%') {
        return Cow::Owned(stripped);
    }
    Cow::Owned(percent_decode(&stripped))
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((h << 4) | l);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

#[inline]
fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn is_search_query_url(url: &str) -> bool {
    url.contains("q=")
        || url.contains("query=")
        || url.contains("p=")
        || url.contains("search_query=")
        || url.contains("/search")
}

fn contains_whole_word(text: &str, word: &str) -> bool {
    let mut start = 0;
    while let Some(rel) = text[start..].find(word) {
        let idx = start + rel;
        let end = idx + word.len();
        let before_ok = idx == 0
            || !text[..idx]
                .chars()
                .next_back()
                .map(|c| c.is_alphanumeric())
                .unwrap_or(false);
        let after_ok = end >= text.len()
            || !text[end..]
                .chars()
                .next()
                .map(|c| c.is_alphanumeric())
                .unwrap_or(false);
        if before_ok && after_ok {
            return true;
        }
        start = idx + 1;
    }
    false
}

pub fn extract_host(raw_input: &str) -> String {
    let mut s = raw_input.trim().to_ascii_lowercase();
    if s.is_empty() {
        return String::new();
    }

    if let Some(pos) = s.find("://") {
        s = s[pos + 3..].to_string();
    }

    if let Some(at_pos) = s.find('@') {
        let slash_pos = s.find('/');
        if slash_pos.map_or(true, |sp| at_pos < sp) {
            s = s[at_pos + 1..].to_string();
        }
    }

    if let Some(stop) = s.find(['/', '?', '#', ' ', '\n', '\t']) {
        s.truncate(stop);
    }

    if let Some(colon) = s.find(':') {
        s.truncate(colon);
    }

    while s.ends_with('.') {
        s.pop();
    }
    s
}

pub fn matches_domain_set(host: &str, domain_set: &HashSet<String>) -> bool {
    if host.is_empty() || domain_set.is_empty() {
        return false;
    }
    let mut current = host;
    loop {
        if domain_set.contains(current) {
            return true;
        }
        match current.find('.') {
            Some(dot) if dot + 1 < current.len() => current = &current[dot + 1..],
            _ => return false,
        }
    }
}
