//! Single-pass O(n) Aho-Corasick multi-pattern matcher.
//! Zero heap allocations on the hot path (`contains_any`).

use std::collections::VecDeque;

#[derive(Default)]
struct Node {
    // Compact sorted small-vec of (byte, next_state) keeps memory tiny (~2-3x smaller than HashMap)
    next: Vec<(u8, usize)>,
    fail: usize,
    is_match: bool,
}

impl Node {
    #[inline]
    fn get(&self, b: u8) -> Option<usize> {
        self.next
            .binary_search_by_key(&b, |&(k, _)| k)
            .ok()
            .map(|idx| self.next[idx].1)
    }

    fn insert(&mut self, b: u8, target: usize) {
        match self.next.binary_search_by_key(&b, |&(k, _)| k) {
            Ok(idx) => self.next[idx].1 = target,
            Err(idx) => self.next.insert(idx, (b, target)),
        }
    }
}

pub struct AhoCorasickMatcher {
    nodes: Vec<Node>,
}

impl AhoCorasickMatcher {
    pub fn new(patterns: &[&str]) -> Self {
        let mut nodes = vec![Node::default()];

        for &raw in patterns {
            if raw.is_empty() {
                continue;
            }
            let lower = raw.to_ascii_lowercase();
            let mut cur = 0usize;
            for b in lower.bytes() {
                if let Some(next_idx) = nodes[cur].get(b) {
                    cur = next_idx;
                } else {
                    let next_idx = nodes.len();
                    nodes.push(Node::default());
                    nodes[cur].insert(b, next_idx);
                    cur = next_idx;
                }
            }
            nodes[cur].is_match = true;
        }

        // Compute failure links via BFS
        let mut queue = VecDeque::new();
        let root_children: Vec<(u8, usize)> = nodes[0].next.clone();
        for (_, child) in root_children {
            nodes[child].fail = 0;
            queue.push_back(child);
        }

        while let Some(state) = queue.pop_front() {
            let children: Vec<(u8, usize)> = nodes[state].next.clone();
            for (b, child) in children {
                let mut fallback = nodes[state].fail;
                while fallback != 0 && nodes[fallback].get(b).is_none() {
                    fallback = nodes[fallback].fail;
                }
                let fail_target = nodes[fallback].get(b).unwrap_or(0);
                nodes[child].fail = fail_target;
                if nodes[fail_target].is_match {
                    nodes[child].is_match = true;
                }
                queue.push_back(child);
            }
        }

        Self { nodes }
    }

    /// Scans `text` in a single O(n) pass with zero heap allocations.
    /// Case-insensitive for ASCII characters.
    #[inline]
    pub fn contains_any(&self, text: &str) -> bool {
        let mut state = 0usize;
        for mut b in text.bytes() {
            b = b.to_ascii_lowercase();
            while state != 0 && self.nodes[state].get(b).is_none() {
                state = self.nodes[state].fail;
            }
            state = self.nodes[state].get(b).unwrap_or(0);
            if self.nodes[state].is_match {
                return true;
            }
        }
        false
    }
}
