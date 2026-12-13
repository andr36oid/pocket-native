//! The console build runs generation, compilation and packaging in separate
//! processes. The prepared plan and completed objects survive process death.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Read};
use std::os::fd::AsRawFd;
use std::os::unix::process::CommandExt;
use std::path::{Component, Path, PathBuf};
use std::process::Command;
use std::time::{Duration, Instant};

use crate::{abi, build, compile, console_cache as cache, decrypt, kit};
use crate::build::Event;
use crate::kit::Prepared;
use crate::rom::Title;

const C_INSTRUCTIONS: usize = 6_000;
const PAUSED: &str = "Build paused";

pub fn prepare(
    rom: &Path,
    work: &Path,
    titles: Option<&Path>,
    key_path: Option<&Path>,
    bios_path: Option<&Path>,
    events: &(dyn Fn(Event) + Sync),
    preview: bool,
) -> Result<(), String> {
    let start = Instant::now();
    let work = work.canonicalize().map_err(error)?;
    let _lock = lock(&work)?;
    stop_if_paused(&work)?;
    let keys = decrypt::load_key_sources(key_path, bios_path)?;
    let rom = rom.canonicalize().map_err(error)?;
    let say = |line: String| events(Event::Note(line));
    let pause = pause_path(&work);
    let paused = || pause.exists();
    let game = kit::unpacked_pausable(&rom, &work, keys.as_ref(), &say, &paused)?;
    let title = Title::load(&game).map_err(error)?;
    let program_id = title.program_id();
    let id = format!("{program_id:016X}");
    let overrides = titles.map(|root| root.join(&id).join("overrides"));
    let overrides = overrides.as_deref().filter(|path| path.is_dir());
    let dir = work.join("recomp");
    let library = dir.join(abi::library_name(program_id));
    let cache_dir = if preview { None } else { cache::directory() };
    let cache_key = cache_dir.as_ref().and_then(|_| match cache::key(&title, overrides) {
        Ok(key) => Some(key),
        Err(problem) => {
            say(format!("Could not check the shared code cache: {problem}"));
            None
        }
    });
    stop_if_paused(&work)?;
    let hit = cache_dir.as_ref().zip(cache_key.as_ref()).is_some_and(|(cache, key)| {
        let cached = cache.join(format!("{key}.so"));
        elf(&cached, true) && fs::create_dir_all(&dir).is_ok() &&
            copy_part(&cached, &library, u64::MAX, &work).is_ok() && elf(&library, true)
    });
    let sources = if hit {
        say("Using previously compiled code for this game".into());
        Vec::new()
    } else {
        stop_if_paused(&work)?;
        let limits = build::ConsoleLimits { instructions_per_file: C_INSTRUCTIONS, preview };
        build::generate_bounded(&game, |_| dir.clone(), overrides, Some(limits), &paused, events)?.sources
    };
    if let Some(parts) = title.mii_parts() {
        let mii = dir.join("CFL_Res.dat");
        fs::write(&mii, parts).map_err(error)?;
        sync_path(&mii)?;
    }
    if game != rom {
        sync_path(&game)?;
    }
    let hand = dir.join("hand");
    if hand.is_dir() {
        sync_path(&hand)?;
    }
    sync_path(&dir)?;
    sync_path(&work)?;
    stop_if_paused(&work)?;
    Prepared { game, id, dir, sources, library, cache_key }.save(&work)?;
    sync_path(&work)?;
    let mut usage = empty_usage();
    // SAFETY: usage points to writable memory for exactly one rusage.
    if unsafe { libc::getrusage(libc::RUSAGE_SELF, &mut usage) } == 0 {
        metric("generate", usage.ru_maxrss, start);
    }
    Ok(())
}

pub fn compile(work: &Path) -> Result<(), String> {
    let work = work.canonicalize().map_err(error)?;
    let _lock = lock(&work)?;
    stop_if_paused(&work)?;
    let prepared = checked_plan(&work)?;
    if prepared.sources.is_empty() {
        return Ok(());
    }
    if std::env::var_os("RECOMP_LD").is_none_or(|value| value.is_empty()) {
        return Err("The console build requires the offline linker".into());
    }
    compile::check()?;
    let sources = &prepared.sources;
    let weights: Vec<u64> = sources.iter().map(|name| {
        let size = fs::metadata(prepared.dir.join(name)).map_or(1, |metadata| metadata.len());
        size.max(1) * if name.ends_with(".c") { 11 } else { 1 }
    }).collect();
    let objects: Vec<PathBuf> = sources.iter().map(|name| prepared.dir.join(name).with_extension("o")).collect();
    let total: u64 = weights.iter().sum();
    let mut completed: u64 = 0;
    let mut count = 0;
    for (object, weight) in objects.iter().zip(&weights) {
        if elf(object, false) {
            completed += weight;
            count += 1;
        }
    }
    progress(count, sources.len(), completed, total);
    let start = Instant::now();
    let mut peak = 0;
    let mut pending = sources.iter().zip(&objects).zip(&weights)
        .filter(|((_, object), _)| !elf(object, false));
    while let Some(((name, object), weight)) = pending.next() {
        stop_if_paused(&work)?;
        let next = if fs::read_to_string(work.join("compile-slots")).is_ok_and(|slots| slots.trim() == "2") {
            pending.next()
        } else {
            None
        };
        let (first, second) = std::thread::scope(|scope| {
            let other = next.map(|((name, object), weight)| {
                let dir = &prepared.dir;
                let work = &work;
                (scope.spawn(move || compile_object(dir, name, object, work)), weight)
            });
            let first = compile_object(&prepared.dir, name, object, &work);
            (first, other.map(|(task, weight)| (task.join().expect("compiler worker panicked"), weight)))
        });
        for (result, weight) in std::iter::once((first, weight)).chain(second) {
            let (unit_peak, begin) = result?;
            peak = peak.max(unit_peak);
            metric("object", unit_peak, begin);
            completed += weight;
            count += 1;
            progress(count, sources.len(), completed, total);
        }
    }
    metric("compile", peak, start);
    if !elf(&prepared.library, true) {
        println!("PHASE\tlink");
        let start = Instant::now();
        let part = prepared.library.with_extension("so.part");
        let mut command = compile::link_command(&objects, &part);
        command.args(["--threads=1", "--strip-all"]);
        let peak = run_child(command, &work, "link")?;
        if !elf(&part, true) {
            return Err("The linker did not finish the game library".into());
        }
        publish(&part, &prepared.library)?;
        metric("link", peak, start);
    }
    if let Some((cache, key)) = cache::directory().zip(prepared.cache_key.as_deref()) {
        let cached = cache.join(format!("{key}.so"));
        if !elf(&cached, true) {
            if let Err(problem) = cache::store(&cache, key, &prepared.library) {
                println!("Could not save the shared code cache: {problem}");
            }
        }
    }
    Ok(())
}

fn compile_object(dir: &Path, name: &str, object: &Path, work: &Path) -> Result<(libc::c_long, Instant), String> {
    let part = object.with_extension("o.part");
    let begin = Instant::now();
    let mut peak = 0;
    for command in compile::checkpoint_steps(dir, name, &part) {
        peak = peak.max(run_child(command, work, name)?);
    }
    if !elf(&part, false) {
        return Err(format!("The compiler did not finish {name}"));
    }
    publish(&part, object)?;
    if name.ends_with(".S") {
        fs::remove_file(dir.join(name).with_extension("pre.s")).map_err(error)?;
    }
    Ok((peak, begin))
}

pub fn finish(work: &Path, preview: bool) -> Result<(), String> {
    let start = Instant::now();
    let work = work.canonicalize().map_err(error)?;
    let _lock = lock(&work)?;
    stop_if_paused(&work)?;
    let prepared = checked_plan(&work)?;
    if !elf(&prepared.library, true) {
        return Err("The game's library is still being built".into());
    }
    let output = work.join("output");
    fs::create_dir_all(&output).map_err(error)?;
    let rom = output.join("game.3ds");
    if !rom.is_file() {
        let preview_source = preview && prepared.game.parent() == work.parent() &&
            prepared.game.file_name().is_some_and(|name| name == "source.3ds" || name == "source.cci");
        if (prepared.game.starts_with(&work) || preview_source) && !prepared.game.is_symlink() {
            publish(&prepared.game, &rom)?;
        } else {
            let size = kit::trimmed_size(&prepared.game).map_err(error)?;
            copy_part(&prepared.game, &rom, size, &work)?;
        }
    }
    let title = Title::load(&rom).map_err(error)?;
    if format!("{:016X}", title.program_id()) != prepared.id {
        return Err("The prepared game ID changed".into());
    }
    let code = output.join("title.so");
    if !elf(&code, true) {
        copy_part(&prepared.library, &code, u64::MAX, &work)?;
    }
    let mii = prepared.dir.join("CFL_Res.dat");
    if mii.is_file() {
        let sysdata = output.join("sysdata");
        fs::create_dir_all(&sysdata).map_err(error)?;
        copy_part(&mii, &sysdata.join("CFL_Res.dat"), u64::MAX, &work)?;
    }
    let mut usage = empty_usage();
    // SAFETY: usage points to writable memory for exactly one rusage.
    if unsafe { libc::getrusage(libc::RUSAGE_SELF, &mut usage) } == 0 {
        metric("package", usage.ru_maxrss, start);
    }
    println!("READY\t{}", prepared.id);
    Ok(())
}

fn checked_plan(work: &Path) -> Result<Prepared, String> {
    let plan = Prepared::load(work)?;
    let valid_source = |source: &String| {
        let path = Path::new(source);
        let relative = match path.components().collect::<Vec<_>>().as_slice() {
            [Component::Normal(_)] => true,
            [Component::Normal(parent), Component::Normal(_)] => *parent == "hand",
            _ => false,
        };
        relative && matches!(path.extension().and_then(|ext| ext.to_str()), Some("c" | "S"))
    };
    let id = u64::from_str_radix(&plan.id, 16).map_err(error)?;
    let cached = plan.cache_key.as_deref().is_some_and(cache::valid_key);
    if plan.id != format!("{id:016X}") || plan.dir != work.join("recomp") ||
        plan.library != plan.dir.join(abi::library_name(id)) ||
        (plan.cache_key.is_some() && !cached) ||
        (plan.sources.is_empty() && (!cached || !elf(&plan.library, true))) ||
        plan.sources.iter().any(|source| !valid_source(source)) {
        return Err("The build plan is incomplete or invalid".into());
    }
    Ok(plan)
}

fn lock(work: &Path) -> Result<File, String> {
    let file = OpenOptions::new().create(true).truncate(false).write(true).open(work.join("lock")).map_err(error)?;
    // SAFETY: the lock belongs to this open descriptor and releases on close.
    if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
        return Err("This build is already running".into());
    }
    Ok(file)
}

fn empty_usage() -> libc::rusage {
    // SAFETY: rusage only contains integers and timeval structs.
    unsafe { std::mem::zeroed() }
}

fn run_child(mut command: Command, work: &Path, label: &str) -> Result<libc::c_long, String> {
    // SAFETY: the child performs only async-signal-safe libc calls before exec.
    unsafe {
        let parent = libc::getpid();
        command.pre_exec(move || {
            if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGKILL) != 0 || libc::getppid() != parent {
                return Err(io::Error::other("the build process ended"));
            }
            Ok(())
        });
    }
    let mut peak = 0;
    for attempt in 0..=2 {
        stop_if_paused(work)?;
        let (status, rss) = wait_child(&mut command, work, label)?;
        peak = peak.max(rss);
        if libc::WIFEXITED(status) && libc::WEXITSTATUS(status) == 0 {
            return Ok(peak);
        }
        if !libc::WIFSIGNALED(status) || libc::WTERMSIG(status) != libc::SIGKILL {
            return Err(format!("{label} failed. Completed files were kept for retry"));
        }
        if attempt < 2 {
            println!("Retrying {label} after the compiler process was killed");
            std::thread::sleep(Duration::from_secs(2));
        }
    }
    Err(format!("Android kept stopping {label} - resume to retry. Completed files were kept"))
}

fn wait_child(command: &mut Command, work: &Path, label: &str) -> Result<(libc::c_int, libc::c_long), String> {
    let mut child = command.spawn().map_err(|why| format!("Starting {label}, {why}"))?;
    let pid = child.id() as libc::pid_t;
    let mut status = 0;
    let mut usage = empty_usage();
    let mut paused = false;
    loop {
        // SAFETY: this process owns the child. Both outputs are writable.
        let done = unsafe { libc::wait4(pid, &mut status, libc::WNOHANG, &mut usage) };
        if done == pid {
            break;
        }
        if done < 0 {
            let why = io::Error::last_os_error();
            if why.kind() != io::ErrorKind::Interrupted {
                return Err(error(why));
            }
        }
        if !paused && pause_path(work).exists() {
            paused = true;
            let _ = child.kill();
        }
        std::thread::sleep(Duration::from_millis(40));
    }
    if paused {
        return Err(PAUSED.into());
    }
    Ok((status, usage.ru_maxrss))
}

fn progress(done: usize, total: usize, completed: u64, weight: u64) {
    println!("PROGRESS\t{done}\t{total}\t{completed}\t{weight}");
}

fn metric(stage: &str, rss: libc::c_long, start: Instant) {
    println!("METRIC\t{stage}\t{rss}\t{}", start.elapsed().as_millis());
}

fn publish(part: &Path, output: &Path) -> Result<(), String> {
    sync_path(part)?;
    fs::rename(part, output).map_err(error)
}

fn sync_path(path: &Path) -> Result<(), String> {
    File::open(path).and_then(|file| file.sync_all())
        .map_err(|error| format!("{}, {error}", path.display()))
}
fn copy_part(input: &Path, output: &Path, size: u64, work: &Path) -> Result<(), String> {
    use std::io::Write;
    let mut input = File::open(input).map_err(error)?.take(size);
    let part = output.with_extension("part");
    let mut file = File::create(&part).map_err(error)?;
    let mut bytes = vec![0; 1024 * 1024];
    loop {
        stop_if_paused(work)?;
        let read = input.read(&mut bytes).map_err(error)?;
        if read == 0 {
            break;
        }
        file.write_all(&bytes[..read]).map_err(error)?;
    }
    file.sync_all().map_err(error)?;
    fs::rename(part, output).map_err(error)
}

fn stop_if_paused(work: &Path) -> Result<(), String> {
    if pause_path(work).exists() { Err(PAUSED.into()) } else { Ok(()) }
}

fn pause_path(work: &Path) -> PathBuf {
    std::env::var_os("POCKET_NATIVE_BUILD_PAUSE").map(PathBuf::from)
        .unwrap_or_else(|| work.join("pause"))
}

fn elf(path: &Path, shared: bool) -> bool {
    let mut header = [0; 20];
    File::open(path).and_then(|mut file| file.read_exact(&mut header)).is_ok() &&
        &header[..7] == b"\x7fELF\x02\x01\x01" && header[16..20] == [if shared { 3 } else { 1 }, 0, 183, 0]
}

fn error(why: impl std::fmt::Display) -> String {
    why.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn retries_the_same_command_after_sigkill() {
        let work = std::env::temp_dir().join(format!("pocket-native-kill-{}", std::process::id()));
        fs::create_dir(&work).unwrap();
        let marker = work.join("started");
        let mut command = Command::new("sh");
        command.args(["-c", r#"if [ ! -e "$1" ]; then : > "$1"; kill -KILL "$$"; fi"#, "test"]);
        command.arg(&marker);
        let result = run_child(command, &work, "test compiler");
        fs::remove_file(marker).unwrap();
        fs::remove_dir(work).unwrap();
        assert!(result.is_ok(), "{result:?}");
    }
}
