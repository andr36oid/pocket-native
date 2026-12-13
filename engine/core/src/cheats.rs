//! andr36oid 2026-12-13: Action Replay / Gateway cheat codes, the format Azahar reads ("[name]" lines, then
//! code lines of two hex words; "*citra_enabled" under a name turns that cheat on). The enabled cheats run once
//! a frame against the game's memory, the way Azahar's cheat engine does.

use std::collections::HashMap;

/// What the cheats read and write: the game's memory as the game sees it.
pub trait CheatMemory {
    fn read(&mut self, addr: u32, out: &mut [u8]) -> bool;
    fn write(&mut self, addr: u32, data: &[u8]) -> bool;
}

impl CheatMemory for crate::memory::Memory {
    fn read(&mut self, addr: u32, out: &mut [u8]) -> bool {
        self.read_bytes_quiet(addr, out)
    }
    fn write(&mut self, addr: u32, data: &[u8]) -> bool {
        self.write_bytes_quiet(addr, data)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Cheat {
    pub name: String,
    pub enabled: bool,
    pub lines: Vec<(u32, u32)>,
}

/// Every cheat of a file, enabled or not. Lines that are not two hex words are left out.
pub fn parse(text: &str) -> Vec<Cheat> {
    let mut out: Vec<Cheat> = Vec::new();
    for raw in text.lines() {
        let line = raw.trim();
        if line.len() > 2 && line.starts_with('[') && line.ends_with(']') {
            out.push(Cheat { name: line[1..line.len() - 1].trim().to_string(), enabled: false, lines: Vec::new() });
            continue;
        }
        let Some(cheat) = out.last_mut() else { continue };
        if line == "*citra_enabled" {
            cheat.enabled = true;
            continue;
        }
        let mut words = line.split_whitespace();
        if let (Some(a), Some(b), None) = (words.next(), words.next(), words.next()) {
            if let (Ok(a), Ok(b)) = (u32::from_str_radix(a, 16), u32::from_str_radix(b, 16)) {
                cheat.lines.push((a, b));
            }
        }
    }
    out.retain(|c| !c.lines.is_empty());
    out
}

fn read32(m: &mut dyn CheatMemory, a: u32) -> u32 {
    let mut b = [0u8; 4];
    if m.read(a, &mut b) { u32::from_le_bytes(b) } else { 0 }
}

fn read16(m: &mut dyn CheatMemory, a: u32) -> u32 {
    let mut b = [0u8; 2];
    if m.read(a, &mut b) { u16::from_le_bytes(b) as u32 } else { 0 }
}

fn read8(m: &mut dyn CheatMemory, a: u32) -> u32 {
    let mut b = [0u8; 1];
    if m.read(a, &mut b) { b[0] as u32 } else { 0 }
}

/// What the cheats did, for the game's log: writes that landed, writes to memory that is not there, and the
/// first written address with what it held before.
#[derive(Default, Debug, Clone)]
pub struct Stats {
    pub writes: u64,
    pub missed: u64,
    pub first: Option<(u32, u32)>,
}

/// Runs one cheat once. `keys` are the buttons held, in the 3DS HID bits (A = 1, B = 2, SELECT = 4, ...).
pub fn run(cheat: &Cheat, memory: &mut dyn CheatMemory, keys: u32) {
    run_counted(cheat, memory, keys, &mut Stats::default());
}

fn put(memory: &mut dyn CheatMemory, stats: &mut Stats, addr: u32, data: &[u8]) {
    if stats.first.is_none() {
        let before = read32(memory, addr);
        stats.first = Some((addr, before));
    }
    if memory.write(addr, data) {
        stats.writes += 1;
    } else {
        stats.missed += 1;
    }
}

/// run, counting into stats.
pub fn run_counted(cheat: &Cheat, memory: &mut dyn CheatMemory, keys: u32, stats: &mut Stats) {
    let (mut offset, mut reg) = (0u32, 0u32);
    let mut skip = 0u32; // conditions that failed and are still open
    let (mut loop_start, mut loop_count, mut looping) = (0usize, 0u32, false);
    let mut i = 0usize;
    let mut steps = 0u32;
    let lines = &cheat.lines;
    while i < lines.len() {
        steps += 1;
        if steps > 100_000 {
            break; // a runaway loop in a broken code
        }
        let (a, b) = lines[i];
        let kind = a >> 28;
        let addr = (a & 0x0FFF_FFFF).wrapping_add(offset);
        let sub = a >> 24;
        let conditional = (3..=0xA).contains(&kind) || sub == 0xDD;
        if skip > 0 {
            if conditional {
                skip += 1;
            } else if sub == 0xD0 {
                skip -= 1;
            } else if sub == 0xD2 {
                skip = 0;
                offset = 0;
                reg = 0;
                looping = false;
            }
            i += 1;
            continue;
        }
        match kind {
            0x0 => {
                put(memory, stats, addr, &b.to_le_bytes());
            }
            0x1 => {
                put(memory, stats, addr, &(b as u16).to_le_bytes());
            }
            0x2 => {
                put(memory, stats, addr, &[b as u8]);
            }
            0x3..=0x6 => {
                let m = read32(memory, addr);
                let pass = match kind {
                    3 => b > m,
                    4 => b < m,
                    5 => b == m,
                    _ => b != m,
                };
                if !pass {
                    skip = 1;
                }
            }
            0x7..=0xA => {
                let (mask, value) = (b >> 16, b & 0xFFFF);
                let m = read16(memory, addr) & !mask & 0xFFFF;
                let pass = match kind {
                    7 => value > m,
                    8 => value < m,
                    9 => value == m,
                    _ => value != m,
                };
                if !pass {
                    skip = 1;
                }
            }
            0xB => offset = read32(memory, addr),
            0xC => {
                loop_start = i + 1;
                loop_count = b;
                looping = true;
            }
            0xE => {
                // EXXXXXXX YYYYYYYY: the next lines hold Y bytes, each word low byte first
                let count = b as usize;
                let words = (count + 3) / 4;
                let mut data = Vec::with_capacity(words * 4);
                for w in 0..words {
                    let line = i + 1 + w / 2;
                    if line >= lines.len() {
                        break;
                    }
                    let word = if w % 2 == 0 { lines[line].0 } else { lines[line].1 };
                    data.extend_from_slice(&word.to_le_bytes());
                }
                data.truncate(count);
                put(memory, stats, addr, &data);
                i += (words + 1) / 2;
            }
            0xD => match sub {
                0xD0 => {}
                0xD1 => {
                    if looping && loop_count > 0 {
                        loop_count -= 1;
                        i = loop_start;
                        continue;
                    }
                    looping = false;
                }
                0xD2 => {
                    offset = 0;
                    reg = 0;
                    looping = false;
                }
                0xD3 => offset = b,
                0xD4 => reg = reg.wrapping_add(b),
                0xD5 => reg = b,
                0xD6 => {
                    put(memory, stats, b.wrapping_add(offset), &reg.to_le_bytes());
                    offset = offset.wrapping_add(4);
                }
                0xD7 => {
                    put(memory, stats, b.wrapping_add(offset), &(reg as u16).to_le_bytes());
                    offset = offset.wrapping_add(2);
                }
                0xD8 => {
                    put(memory, stats, b.wrapping_add(offset), &[reg as u8]);
                    offset = offset.wrapping_add(1);
                }
                0xD9 => reg = read32(memory, b.wrapping_add(offset)),
                0xDA => reg = read16(memory, b.wrapping_add(offset)),
                0xDB => reg = read8(memory, b.wrapping_add(offset)),
                0xDC => offset = offset.wrapping_add(b),
                0xDD => {
                    if keys & b != b {
                        skip = 1;
                    }
                }
                _ => {}
            },
            _ => {}
        }
        i += 1;
    }
}

/// The enabled cheats of a file, ready to run each frame.
pub struct Cheats {
    enabled: Vec<Cheat>,
    pub stats: Stats,
}

impl Cheats {
    pub fn from_text(text: &str) -> Cheats {
        Cheats { enabled: parse(text).into_iter().filter(|c| c.enabled).collect(), stats: Stats::default() }
    }

    pub fn count(&self) -> usize {
        self.enabled.len()
    }

    pub fn run_all(&mut self, memory: &mut dyn CheatMemory, keys: u32) {
        for c in &self.enabled {
            run_counted(c, memory, keys, &mut self.stats);
        }
    }

    /// The first written address and what it holds now, for the log.
    pub fn first_now(&self, memory: &mut dyn CheatMemory) -> Option<(u32, u32)> {
        self.stats.first.map(|(addr, _)| (addr, read32(memory, addr)))
    }
}

/// A plain byte map, for the tests.
#[derive(Default)]
pub struct FakeMemory(pub HashMap<u32, u8>);

impl CheatMemory for FakeMemory {
    fn read(&mut self, addr: u32, out: &mut [u8]) -> bool {
        for (i, b) in out.iter_mut().enumerate() {
            *b = *self.0.get(&addr.wrapping_add(i as u32)).unwrap_or(&0);
        }
        true
    }
    fn write(&mut self, addr: u32, data: &[u8]) -> bool {
        for (i, b) in data.iter().enumerate() {
            self.0.insert(addr.wrapping_add(i as u32), *b);
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn r32(m: &mut FakeMemory, a: u32) -> u32 {
        read32(m, a)
    }

    #[test]
    fn writes_of_each_width() {
        let c = &parse("[w]\n*citra_enabled\n00100000 11223344\n10100010 0000BEEF\n20100020 000000AB\n")[0];
        let mut m = FakeMemory::default();
        run(c, &mut m, 0);
        assert_eq!(r32(&mut m, 0x100000), 0x11223344);
        assert_eq!(read16(&mut m, 0x100010), 0xBEEF);
        assert_eq!(read8(&mut m, 0x100020), 0xAB);
    }

    #[test]
    fn offset_and_conditions() {
        let text = "[c]\n*citra_enabled\nD3000000 00200000\n50000004 00000007\n00000008 00000063\nD0000000 00000000\n";
        let c = &parse(text)[0];
        let mut m = FakeMemory::default();
        run(c, &mut m, 0);
        assert_eq!(r32(&mut m, 0x200008), 0, "the condition failed: no write");
        m.write(0x200004, &7u32.to_le_bytes());
        run(c, &mut m, 0);
        assert_eq!(r32(&mut m, 0x200008), 0x63);
    }

    #[test]
    fn button_codes_run_only_while_held() {
        let c = &parse("[jump]\n*citra_enabled\nDD000000 00000102\n00300000 00000001\nD2000000 00000000\n")[0];
        let mut m = FakeMemory::default();
        run(c, &mut m, 0x2); // B alone
        assert_eq!(r32(&mut m, 0x300000), 0);
        run(c, &mut m, 0x102); // B + R
        assert_eq!(r32(&mut m, 0x300000), 1);
    }

    #[test]
    fn register_pointer_and_loop() {
        // pointer at 0x400000 -> 0x500000; write 5 words of 9 there with the register
        let text = "[p]\n*citra_enabled\nB0400000 00000000\nD5000000 00000009\nC0000000 00000004\nD6000000 00000000\nD1000000 00000000\nD2000000 00000000\n";
        let c = &parse(text)[0];
        let mut m = FakeMemory::default();
        m.write(0x400000, &0x500000u32.to_le_bytes());
        run(c, &mut m, 0);
        for k in 0..5 {
            assert_eq!(r32(&mut m, 0x500000 + 4 * k), 9, "word {k}");
        }
        assert_eq!(r32(&mut m, 0x500000 + 20), 0);
    }

    #[test]
    fn patch_bytes() {
        let c = &parse("[e]\n*citra_enabled\nE0600000 00000006\n44332211 00006655\n")[0];
        let mut m = FakeMemory::default();
        run(c, &mut m, 0);
        let mut b = [0u8; 7];
        m.read(0x600000, &mut b);
        assert_eq!(b, [0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0]);
    }

    #[test]
    fn stats_count_landed_and_missed_writes() {
        struct Half(FakeMemory);
        impl CheatMemory for Half {
            fn read(&mut self, addr: u32, out: &mut [u8]) -> bool { self.0.read(addr, out) }
            fn write(&mut self, addr: u32, data: &[u8]) -> bool { addr < 0x500000 && self.0.write(addr, data) }
        }
        let mut cheats = Cheats::from_text("[two]\n*citra_enabled\n00400000 00000007\n00600000 00000001\n");
        let mut m = Half(FakeMemory::default());
        m.0.write(0x400000, &3u32.to_le_bytes());
        cheats.run_all(&mut m, 0);
        assert_eq!((cheats.stats.writes, cheats.stats.missed), (1, 1));
        assert_eq!(cheats.stats.first, Some((0x400000, 3)));
        assert_eq!(cheats.first_now(&mut m), Some((0x400000, 7)));
    }

    #[test]
    fn only_enabled_cheats_run() {
        let mut cheats = Cheats::from_text("[off]\n00700000 00000001\n\n[on]\n*citra_enabled\n00700004 00000002\n");
        assert_eq!(cheats.count(), 1);
        let mut m = FakeMemory::default();
        cheats.run_all(&mut m, 0);
        assert_eq!(r32(&mut m, 0x700000), 0);
        assert_eq!(r32(&mut m, 0x700004), 2);
    }
}
