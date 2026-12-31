use super::*;
use base64::{read::DecoderReader, write::EncoderWriter};
use openssl::{
    hash::MessageDigest,
    pkcs5::pbkdf2_hmac,
    rand::rand_bytes,
    symm::{Cipher, Crypter, Mode},
};
use sha2::{Digest, Sha256};
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use zeroize::Zeroizing;

const HEADER: &[u8; 8] = b"Nuvora01";
pub type Material = Zeroizing<[u8; 48]>;
fn derive(password: &str, salt: &[u8]) -> anyhow::Result<Material> {
    let mut out = Zeroizing::new([0; 48]);
    out[..16].copy_from_slice(salt);
    pbkdf2_hmac(
        password.as_bytes(),
        salt,
        600_000,
        MessageDigest::sha256(),
        &mut out[16..],
    )?;
    Ok(out)
}
pub async fn fresh(password: &str) -> ApiResult<Material> {
    let password = Zeroizing::new(password.to_owned());
    tokio::task::spawn_blocking(move || {
        let mut salt = [0; 16];
        rand_bytes(&mut salt).map_err(|_| INTERNAL)?;
        derive(&password, &salt).map_err(|_| INTERNAL)
    })
    .await
    .map_err(|_| INTERNAL)?
}
fn cipher(mode: Mode, key: &Material, iv: &[u8]) -> anyhow::Result<Crypter> {
    let mut c = Crypter::new(Cipher::aes_256_gcm(), mode, &key[16..], Some(iv))?;
    c.aad_update(HEADER)?;
    Ok(c)
}

pub struct Export<'a> {
    writer: EncoderWriter<'static, base64::engine::GeneralPurpose, BufWriter<&'a mut File>>,
    cipher: Crypter,
    bytes: u64,
    limit: u64,
    folder: &'a Path,
    buffer: Vec<u8>,
}
impl<'a> Export<'a> {
    pub fn new(file: &'a mut File, key: &Material, storage: &'a Storage) -> ApiResult<Self> {
        let mut nonce = [0; 12];
        rand_bytes(&mut nonce).map_err(|_| INTERNAL)?;
        let mut writer = EncoderWriter::new(BufWriter::with_capacity(65536, file), &STANDARD);
        writer.write_all(HEADER)?;
        writer.write_all(&key[..16])?;
        writer.write_all(&nonce)?;
        Ok(Self {
            writer,
            cipher: cipher(Mode::Encrypt, key, &nonce).map_err(|_| INTERNAL)?,
            bytes: 52,
            limit: storage.limit,
            folder: &storage.folder,
            buffer: Vec::new(),
        })
    }
    pub fn push(&mut self, part: &str) -> ApiResult<()> {
        let before = self.bytes;
        self.bytes += part.len() as u64;
        let encoded = self.bytes.div_ceil(3) * 4;
        if encoded > self.limit {
            return Err(TOO_LARGE);
        }
        if before == 52 || before / CHUNK != self.bytes / CHUNK {
            space(self.folder, 2 * CHUNK + 2 * part.len() as u64)?;
        }
        self.buffer.resize(part.len() + 16, 0);
        let n = self
            .cipher
            .update(part.as_bytes(), &mut self.buffer)
            .map_err(|_| INTERNAL)?;
        self.writer.write_all(&self.buffer[..n])?;
        Ok(())
    }
    pub fn finish(mut self) -> ApiResult<()> {
        let mut block = [0; 16];
        let n = self.cipher.finalize(&mut block).map_err(|_| INTERNAL)?;
        self.writer.write_all(&block[..n])?;
        self.cipher.get_tag(&mut block).map_err(|_| INTERNAL)?;
        self.writer.write_all(&block)?;
        self.writer.finish()?.flush()?;
        Ok(())
    }
}

// Hash the exact submitted bytes, including line breaks. Snapshot the decoded
// ciphertext in an anonymous file so both passes see identical bytes.
struct Encoded<R> {
    src: R,
    hash: Sha256,
    bytes: u64,
    limit: u64,
}
impl<R: Read> Read for Encoded<R> {
    fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
        loop {
            let n = self.src.read(b)?;
            if n == 0 {
                return Ok(0);
            }
            self.bytes += n as u64;
            if self.bytes > self.limit {
                return Err(io::ErrorKind::InvalidData.into());
            }
            self.hash.update(&b[..n]);
            let mut i = 0;
            for j in 0..n {
                if !b[j].is_ascii_whitespace() {
                    b[i] = b[j];
                    i += 1;
                }
            }
            if i > 0 {
                return Ok(i);
            }
        }
    }
}
struct Plain<'a> {
    data: io::Take<&'a mut File>,
    cipher: Crypter,
    tag: Option<[u8; 16]>,
    block: Vec<u8>,
}
impl Read for Plain<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        self.block.resize(out.len(), 0);
        let n = self.data.read(&mut self.block)?;
        if n > 0 {
            return Ok(self.cipher.update(&self.block[..n], out)?);
        }
        if let Some(tag) = self.tag.take() {
            self.cipher.set_tag(&tag)?;
            self.cipher.finalize(&mut [0; 16])?;
        }
        Ok(0)
    }
}
pub fn read(
    input: impl Read,
    password: &str,
    folder: &Path,
    limit: u64,
) -> anyhow::Result<stage::Archive> {
    let mut encoded = Encoded {
        src: BufReader::new(input),
        hash: Sha256::new(),
        bytes: 0,
        limit,
    };
    let mut file = tempfile::tempfile_in(folder)?;
    let len = io::copy(&mut DecoderReader::new(&mut encoded, &STANDARD), &mut file)?;
    anyhow::ensure!(len > 52);
    let fingerprint = hex::encode(encoded.hash.finalize());
    let mut tag = [0; 16];
    file.seek(SeekFrom::End(-16))?;
    file.read_exact(&mut tag)?;
    file.rewind()?;
    let mut prefix = [0; 36];
    file.read_exact(&mut prefix)?;
    anyhow::ensure!(&prefix[..8] == HEADER);
    let key = derive(password, &prefix[8..24])?;
    for pass in 0..2 {
        file.seek(SeekFrom::Start(36))?;
        let mut reader = BufReader::with_capacity(
            65536,
            Plain {
                data: (&mut file).take(len - 52),
                cipher: cipher(Mode::Decrypt, &key, &prefix[24..])?,
                tag: Some(tag),
                block: vec![],
            },
        );
        if pass == 0 {
            io::copy(&mut reader, &mut io::sink())?;
        } else {
            return stage::parse(reader, folder, fingerprint);
        }
    }
    unreachable!()
}
