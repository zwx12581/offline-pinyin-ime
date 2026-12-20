mod engine;
mod tables;

use engine::Engine;
use std::time::Instant;

fn rss_mb() -> f64 {
    if let Ok(s) = std::fs::read_to_string("/proc/self/status") {
        for line in s.lines() {
            if let Some(v) = line.strip_prefix("VmRSS:") {
                if let Some(kb) = v.split_whitespace().next() {
                    if let Ok(kb) = kb.parse::<f64>() {
                        return kb / 1024.0;
                    }
                }
            }
        }
    }
    -1.0
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    // usage: rust-engine <lexicon.tsv.gz> <bigram.tsv.gz> <cases.tsv> [rounds]
    let rounds: usize = args.get(4).and_then(|s| s.parse().ok()).unwrap_or(30);
    let cases_raw = std::fs::read_to_string(&args[3]).unwrap();
    let cases: Vec<(bool, String, String, String)> = cases_raw
        .lines()
        .filter(|l| !l.is_empty())
        .map(|l| {
            let p: Vec<&str> = l.split('\t').collect();
            (p[0] == "9", p[1].to_string(), p.get(2).unwrap_or(&"").to_string(), p[3].to_string())
        })
        .collect();

    let mut e = Engine::new();
    let t0 = Instant::now();
    e.load(&args[1]).unwrap();
    let load_ms = t0.elapsed().as_secs_f64() * 1e3;
    let t1 = Instant::now();
    e.load_bigram(&args[2]).unwrap();
    let bigram_ms = t1.elapsed().as_secs_f64() * 1e3;
    let t2 = Instant::now();
    e.warm_up();
    let warm_ms = t2.elapsed().as_secs_f64() * 1e3;

    println!("LOAD_MS {:.1}", load_ms);
    println!("BIGRAM_MS {:.1}", bigram_ms);
    println!("WARM_MS {:.1}", warm_ms);
    println!("SIZE {} ENTRIES {}", e.size(), e.entry_count());

    let run = |e: &mut Engine, nine: bool, input: &str, prev: &str| -> Vec<String> {
        let cands = if nine {
            e.candidates9(input, prev, 30)
        } else {
            e.candidates(input, prev, 30)
        };
        cands.into_iter().map(|c| c.text).collect()
    };

    // correctness output (also warms caches, same as Java bench)
    for (nine, input, prev, want) in &cases {
        let got = run(&mut e, *nine, input, prev);
        println!(
            "CAND\t{}\t{}\t{}\t{}\t{}",
            if *nine { "9" } else { "26" },
            input,
            prev,
            want,
            got.iter().take(30).cloned().collect::<Vec<_>>().join("|")
        );
    }
    println!("RSS_MB {:.1}", rss_mb());

    for _ in 0..3 {
        for (nine, input, prev, _) in &cases {
            std::hint::black_box(run(&mut e, *nine, input, prev));
        }
    }
    let mut times_us: Vec<f64> = Vec::new();
    for _ in 0..rounds {
        for (nine, input, prev, _) in &cases {
            let s = Instant::now();
            std::hint::black_box(run(&mut e, *nine, input, prev));
            times_us.push(s.elapsed().as_secs_f64() * 1e6);
        }
    }
    times_us.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let n = times_us.len();
    let avg = times_us.iter().sum::<f64>() / n as f64;
    println!(
        "QUERY n={} avg_us={:.1} median_us={:.1} p95_us={:.1} max_us={:.1}",
        n,
        avg,
        times_us[n / 2],
        times_us[(n as f64 * 0.95) as usize],
        times_us[n - 1]
    );
    // distinct per-keystroke prefixes (each queried once; caches only
    // help via shared syllable neighbors, like real typing)
    let mut seen = std::collections::HashSet::new();
    let mut prefixes: Vec<(bool, String)> = Vec::new();
    for (nine, input, _, _) in &cases {
        for len in 2..=input.len() {
            let pre = input[..len].to_string();
            if seen.insert((*nine, pre.clone())) {
                prefixes.push((*nine, pre));
            }
        }
    }
    let mut ptimes: Vec<f64> = Vec::new();
    for (nine, pre) in &prefixes {
        let s = Instant::now();
        std::hint::black_box(run(&mut e, *nine, pre, ""));
        ptimes.push(s.elapsed().as_secs_f64() * 1e6);
    }
    ptimes.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let pn = ptimes.len();
    println!(
        "PREFIX n={} avg_us={:.1} median_us={:.1} p95_us={:.1} max_us={:.1}",
        pn,
        ptimes.iter().sum::<f64>() / pn as f64,
        ptimes[pn / 2],
        ptimes[(pn as f64 * 0.95) as usize],
        ptimes[pn - 1]
    );
    println!("RSS_MB_FINAL {:.1}", rss_mb());
}
