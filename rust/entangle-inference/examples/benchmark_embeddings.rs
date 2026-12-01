//! Encode JSON lines containing [passage ID, passage text] with the production GGUF runtime.
use std::io::{self, BufRead, Write};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let model = std::env::args_os().nth(1).ok_or("missing GGUF path")?;
    let stdin = io::stdin().lock();
    let mut stdout = io::BufWriter::new(io::stdout().lock());
    let mut rows = stdin.lines();
    loop {
        let batch: Vec<(String, String)> = rows
            .by_ref()
            .take(32)
            .map(|line| Ok(serde_json::from_str(&line?)?))
            .collect::<Result<_, Box<dyn std::error::Error>>>()?;
        if batch.is_empty() {
            return Ok(());
        }
        let (ids, texts): (Vec<_>, Vec<_>) = batch.into_iter().unzip();
        let vectors = entangle_inference::embed_texts(&model, &texts)?;
        for (id, vector) in ids.into_iter().zip(vectors) {
            writeln!(stdout, "{}", serde_json::to_string(&(id, vector))?)?;
        }
    }
}
