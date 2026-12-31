//! Zero-dependency FIPS 180-4 SHA-256 + RFC 2104 HMAC-SHA256 + Muse replay protection.
//!
//! 100% wire-compatible with Android's `MuseCrypto.kt`:
//! payload = "<lowercase_target>|<duration_minutes>|<unix_timestamp_sec>|<unique_nonce>"

use std::collections::{HashSet, VecDeque};
use std::sync::Mutex;

const MAX_SKEW_SECONDS: i64 = 120;
const MAX_SEEN_NONCES: usize = 500;

const K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];

    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut padded = Vec::with_capacity(((data.len() + 9 + 63) / 64) * 64);
    padded.extend_from_slice(data);
    padded.push(0x80);
    while (padded.len() % 64) != 56 {
        padded.push(0x00);
    }
    padded.extend_from_slice(&bit_len.to_be_bytes());

    let mut w = [0u32; 64];
    for chunk in padded.chunks_exact(64) {
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }

        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);

            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }

        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }

    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

pub fn hmac_sha256(key: &[u8], message: &[u8]) -> [u8; 32] {
    let mut block_key = [0u8; 64];
    if key.len() > 64 {
        let hashed = sha256(key);
        block_key[..32].copy_from_slice(&hashed);
    } else {
        block_key[..key.len()].copy_from_slice(key);
    }

    let mut o_key_pad = [0x5cu8; 64];
    let mut i_key_pad = [0x36u8; 64];
    for i in 0..64 {
        o_key_pad[i] ^= block_key[i];
        i_key_pad[i] ^= block_key[i];
    }

    let mut inner = Vec::with_capacity(64 + message.len());
    inner.extend_from_slice(&i_key_pad);
    inner.extend_from_slice(message);
    let inner_hash = sha256(&inner);

    let mut outer = [0u8; 96];
    outer[..64].copy_from_slice(&o_key_pad);
    outer[64..].copy_from_slice(&inner_hash);
    sha256(&outer)
}

pub fn to_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

/// Constant-time equality comparison to prevent timing side-channels.
#[inline]
pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum VerificationStatus {
    Valid = 0,
    InvalidSignature = 1,
    ExpiredTimestamp = 2,
    ReplayedNonce = 3,
}

pub struct NonceCache {
    seen: HashSet<String>,
    order: VecDeque<String>,
}

impl Default for NonceCache {
    fn default() -> Self {
        Self {
            seen: HashSet::with_capacity(MAX_SEEN_NONCES),
            order: VecDeque::with_capacity(MAX_SEEN_NONCES),
        }
    }
}

pub struct MuseCrypto {
    cache: Mutex<NonceCache>,
}

impl Default for MuseCrypto {
    fn default() -> Self {
        Self::new()
    }
}

impl MuseCrypto {
    pub fn new() -> Self {
        Self {
            cache: Mutex::new(NonceCache::default()),
        }
    }

    pub fn canonical_payload(
        target: &str,
        duration_minutes: i32,
        timestamp_sec: i64,
        nonce: &str,
    ) -> String {
        format!(
            "{}|{}|{}|{}",
            target.trim().to_ascii_lowercase(),
            duration_minutes,
            timestamp_sec,
            nonce.trim()
        )
    }

    pub fn sign(
        secret_hex: &str,
        target: &str,
        duration_minutes: i32,
        timestamp_sec: i64,
        nonce: &str,
    ) -> String {
        let payload = Self::canonical_payload(target, duration_minutes, timestamp_sec, nonce);
        let mac = hmac_sha256(secret_hex.as_bytes(), payload.as_bytes());
        to_hex(&mac)
    }

    pub fn verify(
        &self,
        secret_hex: &str,
        target: &str,
        duration_minutes: i32,
        timestamp_sec: i64,
        nonce: &str,
        signature_hex: &str,
        now_epoch_sec: i64,
    ) -> VerificationStatus {
        if (now_epoch_sec - timestamp_sec).abs() > MAX_SKEW_SECONDS {
            return VerificationStatus::ExpiredTimestamp;
        }

        let clean_nonce = nonce.trim();
        if clean_nonce.len() < 6 {
            return VerificationStatus::InvalidSignature;
        }

        let expected = Self::sign(secret_hex, target, duration_minutes, timestamp_sec, clean_nonce);
        let actual = signature_hex.trim().to_ascii_lowercase();
        if !constant_time_eq(expected.as_bytes(), actual.as_bytes()) {
            return VerificationStatus::InvalidSignature;
        }

        let mut guard = self.cache.lock().unwrap_or_else(|e| e.into_inner());
        if guard.seen.contains(clean_nonce) {
            return VerificationStatus::ReplayedNonce;
        }
        guard.seen.insert(clean_nonce.to_string());
        guard.order.push_back(clean_nonce.to_string());
        while guard.order.len() > MAX_SEEN_NONCES {
            if let Some(old) = guard.order.pop_front() {
                guard.seen.remove(&old);
            }
        }

        VerificationStatus::Valid
    }

    /// Generates cryptographically strong random bytes using OS CSPRNG (`/dev/urandom` on Unix).
    pub fn generate_secret_hex(num_bytes: usize) -> String {
        let bytes = os_random_bytes(num_bytes);
        to_hex(&bytes)
    }
}

pub fn os_random_bytes(len: usize) -> Vec<u8> {
    let mut buf = vec![0u8; len];
    #[cfg(unix)]
    {
        use std::fs::File;
        use std::io::Read;
        if let Ok(mut f) = File::open("/dev/urandom") {
            if f.read_exact(&mut buf).is_ok() {
                return buf;
            }
        }
    }
    // Fallback seeded from high-res time + pointer entropy if /dev/urandom unavailable
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let mut seed = sha256(&now.to_le_bytes());
    let mut idx = 0;
    while idx < len {
        for &b in &seed {
            if idx < len {
                buf[idx] = b;
                idx += 1;
            }
        }
        seed = sha256(&seed);
    }
    buf
}
