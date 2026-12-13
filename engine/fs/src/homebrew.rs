//! andr36oid 2026-12-13: a homebrew program (.3dsx) as a decrypted CXI, so the recompiler, the console's builder
//! and the engine take it like any other title. The program is relocated to 0x00100000 the way Azahar's 3dsx
//! loader does it, the exheader allows every system call and service, the RomFS a .3dsx carries becomes the
//! title's RomFS (libctru reads it from there when started as a title), and its SMDH becomes the ExeFS icon.
//! Its title ID comes from the file: 0x00040000_F0xxxxx00, xxxxx the low 20 bits of the file's CRC-32.

use crate::FsError;

const BASE: u32 = 0x0010_0000;
const PAGE: u32 = 0x1000;
const MEDIA: usize = 0x200;

/// The CRC-32 (IEEE, as java.util.zip.CRC32) of the bytes.
pub fn crc32(data: &[u8]) -> u32 {
    let mut table = [0u32; 256];
    for (i, slot) in table.iter_mut().enumerate() {
        let mut c = i as u32;
        for _ in 0..8 {
            c = if c & 1 != 0 { 0xEDB8_8320 ^ (c >> 1) } else { c >> 1 };
        }
        *slot = c;
    }
    let mut crc = 0xFFFF_FFFFu32;
    for &b in data {
        crc = table[((crc ^ b as u32) & 0xFF) as usize] ^ (crc >> 8);
    }
    !crc
}

/// The title ID a .3dsx gets: an application ID in a range no Nintendo title uses.
pub fn title_id(file: &[u8]) -> u64 {
    0x0004_0000_F000_0000 | (((crc32(file) & 0xF_FFFF) as u64) << 8)
}

pub fn is_3dsx(data: &[u8]) -> bool {
    data.len() >= 32 && &data[0..4] == b"3DSX"
}

fn u16_at(d: &[u8], at: usize) -> Result<u16, FsError> {
    d.get(at..at + 2).map(|b| u16::from_le_bytes([b[0], b[1]])).ok_or(FsError::Truncated { offset: at, len: d.len() })
}

fn u32_at(d: &[u8], at: usize) -> Result<u32, FsError> {
    d.get(at..at + 4).map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]])).ok_or(FsError::Truncated { offset: at, len: d.len() })
}

fn align(v: u32, to: u32) -> u32 {
    v.div_ceil(to) * to
}

/// The relocated program of a .3dsx.
pub struct Program {
    /// text, rodata and data, each segment from a page boundary; data without its BSS.
    pub image: Vec<u8>,
    pub text_size: u32,
    pub rodata_size: u32,
    pub data_size: u32,
    pub bss_size: u32,
    pub smdh: Option<Vec<u8>>,
    /// the level-3 RomFS image the file carries.
    pub romfs: Option<Vec<u8>>,
}

/// Reads and relocates a .3dsx like Azahar's loader (core/loader/3dsx.cpp).
pub fn load(file: &[u8]) -> Result<Program, FsError> {
    if !is_3dsx(file) {
        return Err(FsError::UnknownFormat);
    }
    let header_size = u16_at(file, 4)? as usize;
    let reloc_header_size = u16_at(file, 6)? as usize;
    let sizes = [u32_at(file, 16)?, u32_at(file, 20)?, u32_at(file, 24)?];
    let bss = u32_at(file, 28)?;
    if bss > sizes[2] || reloc_header_size < 8 || header_size < 32 {
        return Err(FsError::BadRomFs("not a 3dsx this loader knows"));
    }
    let (smdh, romfs) = if header_size >= 44 {
        let (smdh_at, smdh_len, fs_at) = (u32_at(file, 32)? as usize, u32_at(file, 36)? as usize, u32_at(file, 40)? as usize);
        let smdh = file.get(smdh_at..smdh_at + smdh_len).filter(|_| smdh_at != 0 && smdh_len != 0).map(<[u8]>::to_vec);
        let romfs = (fs_at != 0 && fs_at < file.len()).then(|| file[fs_at..].to_vec());
        (smdh, romfs)
    } else {
        (None, None)
    };
    let tables = reloc_header_size / 4;
    let aligned = [align(sizes[0], PAGE), align(sizes[1], PAGE), align(sizes[2], PAGE)];
    let addrs = [BASE, BASE + aligned[0], BASE + aligned[0] + aligned[1]];
    let offsets = [aligned[0], aligned[0] + aligned[1]];
    let starts = [0usize, aligned[0] as usize, (aligned[0] + aligned[1]) as usize];
    let mut image = vec![0u8; (aligned[0] + aligned[1] + aligned[2]) as usize];

    let mut at = header_size;
    let mut counts = vec![0u32; tables * 3];
    for slot in counts.iter_mut() {
        *slot = u32_at(file, at)?;
        at += 4;
    }
    let file_sizes = [sizes[0], sizes[1], sizes[2] - bss];
    for seg in 0..3 {
        let len = file_sizes[seg] as usize;
        let bytes = file.get(at..at + len).ok_or(FsError::Truncated { offset: at, len: file.len() })?;
        image[starts[seg]..starts[seg] + len].copy_from_slice(bytes);
        at += len;
    }
    let translate = |addr: u32| -> u32 {
        if addr < offsets[0] {
            addrs[0] + addr
        } else if addr < offsets[1] {
            addrs[1] + addr - offsets[0]
        } else {
            addrs[2] + addr - offsets[1]
        }
    };
    for seg in 0..3 {
        let end = starts[seg] + aligned[seg] as usize;
        for table in 0..tables {
            // each table walks the segment from its start
            let mut pos = starts[seg];
            let n = counts[seg * tables + table] as usize;
            for _ in 0..n {
                let skip = u16_at(file, at)? as usize;
                let patch = u16_at(file, at + 2)? as usize;
                at += 4;
                if table >= 2 {
                    continue; // tables this format does not define
                }
                pos += skip * 4;
                for _ in 0..patch {
                    if pos + 4 > end {
                        break;
                    }
                    let orig = u32::from_le_bytes(image[pos..pos + 4].try_into().unwrap());
                    let kind = orig >> 28;
                    let target = translate(orig & 0x0FFF_FFFF);
                    let value = if table == 0 {
                        if kind != 0 {
                            return Err(FsError::BadRomFs("unknown absolute relocation"));
                        }
                        target
                    } else {
                        let here = BASE + pos as u32;
                        let rel = target.wrapping_sub(here);
                        match kind {
                            0 => rel,
                            1 => rel & !(1 << 31),
                            _ => return Err(FsError::BadRomFs("unknown relative relocation")),
                        }
                    };
                    image[pos..pos + 4].copy_from_slice(&value.to_le_bytes());
                    pos += 4;
                }
            }
        }
    }
    // .code holds data up to its file size; BSS is mapped after it
    image.truncate(starts[2] + file_sizes[2] as usize);
    Ok(Program { image, text_size: sizes[0], rodata_size: sizes[1], data_size: file_sizes[2], bss_size: bss, smdh, romfs })
}

/// An 8-letter exheader name from the SMDH's English short title, else HOMEBREW.
fn short_name(smdh: Option<&[u8]>) -> [u8; 8] {
    let mut out = *b"HOMEBREW";
    if let Some(s) = smdh.filter(|s| s.len() >= 0x8 + 2 * 0x200 && &s[0..4] == b"SMDH") {
        let english = &s[0x8 + 0x200..0x8 + 0x200 + 0x80];
        let letters: Vec<u8> = english
            .chunks_exact(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .take_while(|&c| c != 0)
            .filter_map(|c| char::from_u32(c as u32))
            .filter(|c| c.is_ascii_alphanumeric())
            .map(|c| c.to_ascii_uppercase() as u8)
            .take(8)
            .collect();
        if !letters.is_empty() {
            out = [0; 8];
            out[..letters.len()].copy_from_slice(&letters);
        }
    }
    out
}

/// The services a homebrew program may ask for; an HLE kernel does not check, the list is for completeness.
const SERVICES: [&str; 34] = [
    "APT:U", "ac:u", "am:net", "boss:U", "cam:u", "cecd:u", "cfg:u", "csnd:SND", "dsp::DSP", "frd:u", "fs:USER",
    "gsp::Gpu", "gsp::Lcd", "hid:USER", "http:C", "ir:rst", "ir:u", "ir:USER", "mic:u", "ndm:u", "news:u",
    "nwm::UDS", "ptm:u", "soc:U", "ssl:C", "y2r:u", "ldr:ro", "act:u", "cfg:nor", "nim:aoc", "qtm:s", "pxi:dev",
    "mvd:STD", "srv:pm",
];

/// The .3dsx as a decrypted CXI.
pub fn to_cxi(file: &[u8]) -> Result<Vec<u8>, FsError> {
    let program = load(file)?;
    let id = title_id(file);
    let pages = |n: u32| n.div_ceil(PAGE);
    let text = (BASE, pages(program.text_size), program.text_size);
    let rodata = (BASE + align(program.text_size, PAGE), pages(program.rodata_size), program.rodata_size);
    let data = (rodata.0 + align(program.rodata_size, PAGE), pages(program.data_size), program.data_size);

    // exheader, 0x800: SCI, ACI, and the ACI again where the access descriptor keeps its copy
    let mut ex = vec![0u8; 0x800];
    ex[0..8].copy_from_slice(&short_name(program.smdh.as_deref()));
    ex[0x0D] = 0x02; // an SD application, code not compressed
    for (at, (addr, n, size)) in [(0x10, text), (0x20, rodata), (0x30, data)] {
        ex[at..at + 4].copy_from_slice(&addr.to_le_bytes());
        ex[at + 4..at + 8].copy_from_slice(&n.to_le_bytes());
        ex[at + 8..at + 12].copy_from_slice(&size.to_le_bytes());
    }
    ex[0x1C..0x20].copy_from_slice(&0x4_0000u32.to_le_bytes()); // stack, as homebrew build files give it
    ex[0x3C..0x40].copy_from_slice(&program.bss_size.to_le_bytes());
    ex[0x1C8..0x1D0].copy_from_slice(&id.to_le_bytes()); // jump ID
    let aci = 0x200;
    ex[aci..aci + 8].copy_from_slice(&id.to_le_bytes());
    ex[aci + 0x08..aci + 0x0C].copy_from_slice(&2u32.to_le_bytes());
    ex[aci + 0x0E] = 0x04; // processor 0, affinity mask 1, 64 MiB mode
    ex[aci + 0x0F] = 0x30; // main thread priority
    for (i, name) in SERVICES.iter().enumerate() {
        let at = aci + 0x50 + i * 8;
        ex[at..at + name.len()].copy_from_slice(name.as_bytes());
    }
    let mut caps = Vec::new();
    for i in 0..6u32 {
        caps.push(0xF000_0000 | (i << 24) | 0x00FF_FFFF); // every system call
    }
    caps.push(0xFE00_0200); // handle table
    caps.push(0xFF00_0100); // application memory
    for i in 0..28 {
        let at = aci + 0x170 + i * 4;
        ex[at..at + 4].copy_from_slice(&caps.get(i).copied().unwrap_or(0xFFFF_FFFF).to_le_bytes());
    }
    let copy = ex[aci..aci + 0x200].to_vec();
    ex[0x600..0x800].copy_from_slice(&copy);

    // ExeFS: .code, and the SMDH as icon
    let mut files: Vec<(&str, &[u8])> = vec![(".code", &program.image)];
    if let Some(smdh) = program.smdh.as_deref() {
        files.push(("icon", smdh));
    }
    let mut exefs = vec![0u8; 0x200];
    for (i, (name, bytes)) in files.iter().enumerate() {
        let offset = exefs.len() - 0x200;
        exefs[i * 0x10..i * 0x10 + name.len()].copy_from_slice(name.as_bytes());
        exefs[i * 0x10 + 8..i * 0x10 + 12].copy_from_slice(&(offset as u32).to_le_bytes());
        exefs[i * 0x10 + 12..i * 0x10 + 16].copy_from_slice(&(bytes.len() as u32).to_le_bytes());
        exefs.extend_from_slice(bytes);
        exefs.resize(exefs.len().next_multiple_of(MEDIA), 0);
    }

    // RomFS: an IVFC header whose level 3 starts at 0x1000, then the file's level-3 image
    let romfs = program.romfs.as_ref().map(|level3| {
        let mut r = vec![0u8; 0x1000];
        r[0..4].copy_from_slice(b"IVFC");
        r[4..8].copy_from_slice(&0x1_0000u32.to_le_bytes());
        r[8..12].copy_from_slice(&0x20u32.to_le_bytes()); // master hash size
        for level in 0..3 {
            let at = 0x0C + level * 0x18;
            r[at + 0x10..at + 0x14].copy_from_slice(&12u32.to_le_bytes()); // 4 KiB blocks
        }
        r[0x0C + 2 * 0x18 + 8..0x0C + 2 * 0x18 + 16].copy_from_slice(&(level3.len() as u64).to_le_bytes());
        r.extend_from_slice(level3);
        r.resize(r.len().next_multiple_of(MEDIA), 0);
        r
    });

    let exefs_at = 0x200 + 0x800;
    let romfs_at = (exefs_at + exefs.len()).next_multiple_of(0x1000);
    let end = romfs.as_ref().map_or(exefs_at + exefs.len(), |r| romfs_at + r.len());
    let mut out = vec![0u8; end];
    let h = 0x100;
    out[h..h + 4].copy_from_slice(b"NCCH");
    out[h + 0x04..h + 0x08].copy_from_slice(&((end / MEDIA) as u32).to_le_bytes());
    out[h + 0x08..h + 0x10].copy_from_slice(&id.to_le_bytes());
    out[h + 0x10..h + 0x12].copy_from_slice(b"00");
    out[h + 0x12..h + 0x14].copy_from_slice(&2u16.to_le_bytes());
    out[h + 0x18..h + 0x20].copy_from_slice(&id.to_le_bytes());
    out[h + 0x50..h + 0x5A].copy_from_slice(b"CTR-H-HBRW");
    out[h + 0x80..h + 0x84].copy_from_slice(&0x400u32.to_le_bytes());
    out[h + 0x88 + 4] = 1; // a CTR title
    out[h + 0x88 + 5] = if romfs.is_some() { 0x03 } else { 0x02 }; // executable, with data
    out[h + 0x88 + 7] = 0x04 | if romfs.is_some() { 0 } else { 0x02 }; // stored in the clear, no RomFS
    out[h + 0xA0..h + 0xA4].copy_from_slice(&((exefs_at / MEDIA) as u32).to_le_bytes());
    out[h + 0xA4..h + 0xA8].copy_from_slice(&((exefs.len() / MEDIA) as u32).to_le_bytes());
    out[h + 0xA8..h + 0xAC].copy_from_slice(&1u32.to_le_bytes());
    if let Some(r) = &romfs {
        out[h + 0xB0..h + 0xB4].copy_from_slice(&((romfs_at / MEDIA) as u32).to_le_bytes());
        out[h + 0xB4..h + 0xB8].copy_from_slice(&((r.len() / MEDIA) as u32).to_le_bytes());
        out[h + 0xB8..h + 0xBC].copy_from_slice(&8u32.to_le_bytes());
        out[romfs_at..romfs_at + r.len()].copy_from_slice(r);
    }
    out[0x200..0xA00].copy_from_slice(&ex);
    out[exefs_at..exefs_at + exefs.len()].copy_from_slice(&exefs);
    Ok(out)
}

/// The .3dsx as a one-partition cartridge, its CXI the game partition at 0x4000, as the console's builder and
/// game list take games.
pub fn to_cci(file: &[u8]) -> Result<Vec<u8>, FsError> {
    let cxi = to_cxi(file)?;
    let start = 0x4000usize;
    let mut out = vec![0u8; start];
    out.extend_from_slice(&cxi);
    out.resize(out.len().next_multiple_of(MEDIA), 0);
    let h = 0x100;
    out[h..h + 4].copy_from_slice(b"NCSD");
    let units = (out.len() / MEDIA) as u32;
    out[h + 0x04..h + 0x08].copy_from_slice(&units.to_le_bytes());
    out[h + 0x08..h + 0x10].copy_from_slice(&title_id(file).to_le_bytes());
    out[h + 0x20..h + 0x24].copy_from_slice(&((start / MEDIA) as u32).to_le_bytes());
    out[h + 0x24..h + 0x28].copy_from_slice(&((cxi.len().next_multiple_of(MEDIA) / MEDIA) as u32).to_le_bytes());
    out[0x188 + 5] = 1; // card type: inner device
    out[0x188 + 4] = 1; // a CTR card
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// a 3dsx with a text and a rodata page, two relocations in text: an absolute one to rodata+8 and a relative
    /// one to text+0, and a data segment of 8 bytes plus 0x10 of BSS.
    fn sample() -> Vec<u8> {
        let mut f = Vec::new();
        f.extend_from_slice(b"3DSX");
        f.extend_from_slice(&32u16.to_le_bytes());
        f.extend_from_slice(&8u16.to_le_bytes());
        f.extend_from_slice(&0u32.to_le_bytes());
        f.extend_from_slice(&0u32.to_le_bytes());
        f.extend_from_slice(&0x10u32.to_le_bytes()); // text
        f.extend_from_slice(&0x10u32.to_le_bytes()); // rodata
        f.extend_from_slice(&0x18u32.to_le_bytes()); // data with bss
        f.extend_from_slice(&0x10u32.to_le_bytes()); // bss
        // relocation counts: text 1 absolute, 1 relative; rodata none; data none
        for n in [1u32, 1, 0, 0, 0, 0] {
            f.extend_from_slice(&n.to_le_bytes());
        }
        // text: word0 -> rodata+8 (segment address 0x1000+8), word1 -> text+0 relative, words 2,3 plain
        for w in [0x0000_1008u32, 0x0000_0000, 0xAAAA_AAAA, 0xBBBB_BBBB] {
            f.extend_from_slice(&w.to_le_bytes());
        }
        f.extend_from_slice(&[0x11; 0x10]); // rodata
        f.extend_from_slice(&[0x22; 0x08]); // data
        // text relocations: absolute skip 0 patch 1; relative skip 1 patch 1
        for (skip, patch) in [(0u16, 1u16), (1, 1)] {
            f.extend_from_slice(&skip.to_le_bytes());
            f.extend_from_slice(&patch.to_le_bytes());
        }
        f
    }

    #[test]
    fn crc_matches_java() {
        assert_eq!(crc32(b"123456789"), 0xCBF4_3926);
    }

    #[test]
    fn relocates_like_azahar() {
        let p = load(&sample()).unwrap();
        let word = |at: usize| u32::from_le_bytes(p.image[at..at + 4].try_into().unwrap());
        assert_eq!(word(0), 0x0010_1008, "absolute: rodata+8");
        assert_eq!(word(4), 0x0010_0000u32.wrapping_sub(0x0010_0004), "relative: text+0 from word 1");
        assert_eq!(word(8), 0xAAAA_AAAA);
        assert_eq!(&p.image[0x1000..0x1010], &[0x11; 0x10]);
        assert_eq!(&p.image[0x2000..0x2008], &[0x22; 0x08]);
        assert_eq!(p.image.len(), 0x2008);
        assert_eq!((p.data_size, p.bss_size), (8, 0x10));
    }

    #[test]
    fn the_cxi_loads_as_a_title() {
        let file = sample();
        let cxi = to_cxi(&file).unwrap();
        let path = std::env::temp_dir().join(format!("hb-{}.cxi", std::process::id()));
        std::fs::write(&path, &cxi).unwrap();
        let title = crate::Title::load(&path).unwrap();
        let _ = std::fs::remove_file(&path);
        assert_eq!(title.program_id(), title_id(&file));
        assert_eq!(title.program_id() >> 32, 0x0004_0000);
        assert_eq!(title.exheader.text.address, 0x0010_0000);
        assert_eq!(title.exheader.rodata.address, 0x0010_1000);
        assert_eq!(title.exheader.data.address, 0x0010_2000);
        assert_eq!(title.exheader.bss_size, 0x10);
        assert!(title.romfs.is_none());
        assert_eq!(title.code().unwrap(), load(&file).unwrap().image);
        assert_eq!(title.exheader.service_access.len(), 34);
        assert_ne!(title.exheader.allowed_svcs[0], 0);
    }

    /// the console's builder and game list take cartridges: the CXI goes in a one-partition .3ds
    #[test]
    fn the_cartridge_holds_the_cxi_as_its_game_partition() {
        let file = sample();
        let cci = to_cci(&file).unwrap();
        assert!(crate::ncsd::Ncsd::detect(&cci));
        let card = crate::ncsd::Ncsd::parse(&cci).unwrap();
        let game = card.executable_partition().unwrap();
        assert_eq!(game.offset, 0x4000);
        assert_eq!(&cci[game.offset as usize..], &to_cxi(&file).unwrap()[..]);
        assert_eq!(card.image_size, cci.len() as u64);
        assert_eq!(card.media_id, title_id(&file));
        let path = std::env::temp_dir().join(format!("hb-{}.3ds", std::process::id()));
        std::fs::write(&path, &cci).unwrap();
        let title = crate::Title::load(&path).unwrap();
        let _ = std::fs::remove_file(&path);
        assert_eq!(title.program_id(), title_id(&file));
    }

    /// a real one, when POCKET_TEST_3DSX names it (MineSweeper3D carries a RomFS)
    #[test]
    fn a_real_3dsx_with_its_romfs() {
        let Ok(path) = std::env::var("POCKET_TEST_3DSX") else { return };
        let file = std::fs::read(path).unwrap();
        let cxi = to_cxi(&file).unwrap();
        let out = std::env::temp_dir().join(format!("hb-real-{}.cxi", std::process::id()));
        std::fs::write(&out, &cxi).unwrap();
        let title = crate::Title::load(&out).unwrap();
        let _ = std::fs::remove_file(&out);
        let romfs = title.romfs.as_ref().expect("its RomFS");
        assert!(romfs.root().is_ok());
        assert!(title.exefs.find("icon").is_some());
        assert!(!title.exheader.title.is_empty());
    }
}
