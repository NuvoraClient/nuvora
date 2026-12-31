use crate::api::{ApiResult, INTERNAL};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce, Tag, aead::AeadInPlace};
use argon2::{Algorithm, Argon2, Params, Version};
use base64::{Engine, engine::general_purpose::STANDARD};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

pub fn digest(raw: &str) -> String {
    hex::encode(Sha256::digest(raw.as_bytes()))
}
fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0u8; N];
    getrandom::fill(&mut bytes).expect("No system randomness");
    bytes
}
pub fn token() -> String {
    hex::encode(random::<32>())
}
async fn derive(password: &str, salt: [u8; 16]) -> ApiResult<String> {
    // Bound simultaneous 32 MiB allocations independently of Tokio's worker count.
    static TASKS: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(2);
    let permit = TASKS.acquire().await.map_err(|_| INTERNAL)?;
    let secret = password.to_owned();
    tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let params = Params::new(32768, 3, 1, Some(32)).map_err(|_| INTERNAL)?;
        let mut key = [0u8; 32];
        Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
            .hash_password_into(secret.as_bytes(), &salt, &mut key)
            .map_err(|_| INTERNAL)?;
        Ok(format!("v1:{}:{}", hex::encode(salt), hex::encode(key)))
    })
    .await
    .map_err(|_| INTERNAL)?
}
pub async fn hash(password: &str) -> ApiResult<String> {
    derive(password, random()).await
}
pub async fn matches(password: &str, encoded: &str) -> ApiResult<bool> {
    let mut salt = random();
    if let Some(s) = encoded.split(':').nth(1) {
        let _ = hex::decode_to_slice(s, &mut salt);
    }
    let computed = derive(password, salt).await?;
    Ok(bool::from(computed.as_bytes().ct_eq(encoded.as_bytes())))
}

pub struct Vault(Aes256Gcm);
impl Vault {
    pub fn new(key: &str) -> anyhow::Result<Self> {
        let mut bytes = [0; 32];
        hex::decode_to_slice(key, &mut bytes)
            .map_err(|_| anyhow::anyhow!("NUVORA_MEDIA_KEY requires 32 hex-encoded bytes"))?;
        Ok(Self(Aes256Gcm::new((&bytes).into())))
    }
    pub fn seal(&self, value: &str) -> ApiResult<String> {
        Ok(STANDARD.encode(self.seal_bytes(value.as_bytes().to_vec())?))
    }
    pub(crate) fn seal_bytes(&self, mut data: Vec<u8>) -> ApiResult<Vec<u8>> {
        let nonce = random::<12>();
        let tag = self
            .0
            .encrypt_in_place_detached(Nonce::from_slice(&nonce), b"", &mut data)
            .map_err(|_| INTERNAL)?;
        Ok([nonce.as_slice(), tag.as_slice(), &data].concat())
    }
    pub fn open(&self, value: &str) -> ApiResult<String> {
        let data = STANDARD.decode(value).map_err(|_| INTERNAL)?;
        String::from_utf8(self.open_bytes(data)?).map_err(|_| INTERNAL)
    }
    pub(crate) fn open_bytes(&self, mut data: Vec<u8>) -> ApiResult<Vec<u8>> {
        if data.len() < 28 {
            return Err(INTERNAL);
        }
        let (head, body) = data.split_at_mut(28);
        self.0
            .decrypt_in_place_detached(
                Nonce::from_slice(&head[..12]),
                b"",
                body,
                Tag::from_slice(&head[12..]),
            )
            .map_err(|_| INTERNAL)?;
        data.drain(..28);
        Ok(data)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn beta4_password() {
        let old = "v1:00112233445566778899aabbccddeeff:afcdddff4030bd4b1ef634b15c6ddeda7846a55c3707edb9b3879ae4b4d102e8";
        assert!(matches("synthetic password", old).await.unwrap());
        assert!(!matches("wrong", old).await.unwrap());
    }
    #[test]
    fn beta4_vault() {
        let v = Vault::new(&"12".repeat(32)).unwrap();
        let old = "rNvEnfpdsTHAGu8Bkb1T9ppaunHSmOFW5rQ4zW3m4glqmHGIuJg+wGu0+DgOIsDgKkMlLA==";
        assert_eq!(v.open(old).unwrap(), "https://media.invalid/φ");
        assert!(v.open(&old.replace("rN", "rM")).is_err());
        assert!(v.open("aA==").is_err());
        assert_eq!(v.open(&v.seal("test").unwrap()).unwrap(), "test");
    }
}
