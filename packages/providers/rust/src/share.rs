use anyhow::{Context, Result, ensure};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD as B64};
use futures_util::{Stream, StreamExt};
use serde_json::{Value, json};
use smb::{
    Client, ClientConfig, CreateOptions, FileAccessMask, FileBasicInformation, FileCreateArgs,
    FileDirectoryInformation, GetLen, ReadAt, Resource, UncPath,
};
use std::{collections::VecDeque, net::IpAddr, time::Duration};
use url::Url;

pub fn private(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(v) => v.is_private(),
        IpAddr::V6(v) => v.is_unique_local(),
    }
}
fn valid(name: &str) -> bool {
    !name.trim().is_empty()
        && name.encode_utf16().count() <= 255
        && !name.ends_with(['.', ' '])
        && !name
            .chars()
            .any(|c| c.is_control() || r#"/\:*?"<>|"#.contains(c))
}
fn video(name: &str) -> bool {
    name.rsplit_once('.').is_some_and(|(stem, ext)| {
        !stem.is_empty()
            && matches!(
                ext.to_ascii_lowercase().as_str(),
                "mp4" | "mkv" | "avi" | "m4v" | "ts" | "mov" | "webm" | "m2ts" | "mpg" | "mpeg"
            )
    })
}
fn relative(link: &str) -> Result<String> {
    let (key, ext) = link
        .strip_prefix("https://smb.invalid/")
        .and_then(|s| s.split_once('.'))
        .context("Invalid share link")?;
    ensure!(key.len() <= 10924);
    let path = String::from_utf8(B64.decode(key)?)?;
    ensure!(
        path.encode_utf16().count() <= 2048
            && path.split('/').all(valid)
            && video(&path)
            && path.rsplit('.').next() == Some(ext)
    );
    Ok(path)
}
pub struct Share {
    client: Client,
    root: UncPath,
    base: String,
}
impl Share {
    pub async fn connect(endpoint: &Value, lan: bool) -> Result<Self> {
        ensure!(lan && super::endpoint("smb", "full", endpoint).is_ok());
        let raw = endpoint["url"].as_str().context("Missing endpoint")?;
        let url = Url::parse(raw)?;
        let parts = super::share_path(raw).context("Invalid folder")?;
        ensure!(parts.iter().all(|s| valid(s)));
        let host = url
            .host_str()
            .context("Missing host")?
            .trim_matches(['[', ']']);
        let mut answers = tokio::net::lookup_host((host, 445)).await?;
        let ip = answers.next().context("No addresses")?.ip().to_canonical();
        ensure!(
            private(ip) && answers.all(|a| private(a.ip())),
            "Private address required"
        );
        let root: UncPath = format!(r"\\{ip}\{}", parts[0]).parse()?;
        let mut config = ClientConfig {
            dfs: false,
            ..Default::default()
        };
        config.connection.allow_unsigned_guest_access = false;
        config.connection.timeout = Some(Duration::from_secs(12));
        config.connection.compression_enabled = false;
        let client = Client::new(config);
        client
            .share_connect(
                &root,
                endpoint["username"].as_str().context("Username")?,
                endpoint["password"]
                    .as_str()
                    .context("Password")?
                    .to_owned(),
            )
            .await?;
        let share = Self {
            client,
            root,
            base: parts[1..].join("/"),
        };
        share.check_parents(&share.base).await?;
        Ok(share)
    }
    async fn open(&self, path: &str) -> Result<Resource> {
        let args =
            FileCreateArgs::make_open_existing(FileAccessMask::new().with_generic_read(true))
                .with_options(CreateOptions::new().with_open_reparse_point(true));
        let mut target = self.root.clone();
        if !path.is_empty() {
            target = target.with_path(&path.replace('/', "\\"));
        }
        let resource = self.client.create_file(&target, &args).await?;
        ensure!(
            !match &resource {
                Resource::File(file) => file.handle(),
                Resource::Directory(dir) => dir.handle(),
                _ => anyhow::bail!("Invalid share"),
            }
            .query_info::<FileBasicInformation>()
            .await?
            .file_attributes
            .reparse_point()
        );
        Ok(resource)
    }
    async fn check_parents(&self, path: &str) -> Result<()> {
        for (i, _) in path.match_indices('/') {
            let parent = self.open(&path[..i]).await?;
            ensure!(parent.is_dir());
            parent.as_dir().context("Expected folder")?.close().await?;
        }
        Ok(())
    }
    fn joined(&self, extra: &str) -> String {
        if self.base.is_empty() {
            extra.to_owned()
        } else if extra.is_empty() {
            self.base.clone()
        } else {
            format!("{}/{extra}", self.base)
        }
    }
    pub fn files(self, test: bool) -> impl Stream<Item = Result<Value>> {
        async_stream::try_stream! {
            let mut todo=VecDeque::from([String::new()]);
            let (mut folders,mut files)=(1,0);
            while let Some(prefix)=todo.pop_front(){
                let folder=self.open(&self.joined(&prefix)).await?;
                let Resource::Directory(dir)=folder else {Err(anyhow::anyhow!("Expected directory"))?;unreachable!()};let dir=std::sync::Arc::new(dir);
                let mut entries=smb::Directory::query::<FileDirectoryInformation>(&dir,"*").await?;
                while let Some(item)=entries.next().await{
                    let item=item?;
                    if test {break}
                    let name=item.file_name.to_string();
                    if !valid(&name) || item.file_attributes.reparse_point(){continue}
                    let path=if prefix.is_empty(){name.clone()}else{format!("{prefix}/{name}")};
                    if path.encode_utf16().count()>2048{Err(anyhow::anyhow!("Path too long"))?;}
                    if item.file_attributes.directory(){
                        folders+=1;
                        if folders>4096{Err(anyhow::anyhow!("Folder limit"))?;}
                        todo.push_back(path);
                    }else if item.end_of_file>0 && video(&name){
                        files+=1;
                        if files>250000{Err(anyhow::anyhow!("File limit"))?;}
                        let ext=name.rsplit('.').next().unwrap();
                        let url=format!("https://smb.invalid/{}.{ext}",B64.encode(path));
                        yield json!({"url":url,"title":name.chars().take(250).collect::<String>(),"group":"SMB","kind":"vod","providerId":"","duration":1});
                    }
                }
                drop(entries);
                dir.close().await?;
            }
            self.client.close().await?;
        }
    }
    pub async fn read(
        self,
        link: &str,
        range: Option<&str>,
    ) -> Result<(Span, impl Stream<Item = Result<Vec<u8>>> + use<>)> {
        let path = self.joined(&relative(link)?);
        self.check_parents(&path).await?;
        let resource = self.open(&path).await?;
        let size = resource.as_file().context("Not file")?.get_len().await?;
        let span = Span::parse(size, range)?;
        Ok((
            span,
            async_stream::try_stream! {
                let file=resource.as_file().context("Missing file")?;
                let mut pos=span.start;
                while pos<span.stop{
                    let mut bytes=vec![0;(span.stop-pos).min(65536) as usize];
                    let n=file.read_at(&mut bytes,pos).await?;
                    if n==0{Err(anyhow::anyhow!("Incomplete file"))?;}
                    pos+=n as u64;
                    bytes.truncate(n);
                    yield bytes;
                }
                file.close().await?;
                self.client.close().await?;
            },
        ))
    }
}
#[derive(Clone, Copy, Debug)]
pub struct Span {
    pub size: u64,
    pub start: u64,
    pub stop: u64,
}
impl Span {
    fn parse(size: u64, range: Option<&str>) -> Result<Self> {
        ensure!(size > 0 && size <= 9007199254740991);
        let mut span = Self {
            size,
            start: 0,
            stop: size,
        };
        if let Some(range) = range {
            let (start, end) = range
                .strip_prefix("bytes=")
                .and_then(|r| r.split_once('-'))
                .context("Invalid range")?;
            ensure!(
                [start, end]
                    .iter()
                    .all(|p| p.len() <= 16 && p.bytes().all(|b| b.is_ascii_digit()))
            );
            if start.is_empty() {
                span.start = size.saturating_sub(end.parse()?);
            } else {
                span.start = start.parse()?;
                if !end.is_empty() {
                    span.stop = size.min(end.parse::<u64>()? + 1);
                }
            }
        }
        Ok(span)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn paths_networks_ranges() {
        for ip in [
            "127.0.0.1",
            "::1",
            "1.1.1.1",
            "169.254.1.1",
            "::ffff:127.0.0.1",
        ] {
            assert!(!private(ip.parse().unwrap()))
        }
        for path in [
            "../movie.mp4",
            "a./b.mp4",
            "a:b.mp4",
            "a\\b.mp4",
            "a//b.mp4",
            "a/b.exe",
        ] {
            assert!(relative(&format!("https://smb.invalid/{}.mp4", B64.encode(path))).is_err());
        }
        assert_eq!(Span::parse(8192, Some("bytes=-12")).unwrap().start, 8180);
        assert_eq!(Span::parse(8192, Some("bytes=10-19")).unwrap().stop, 20);
        assert!(Span::parse(8192, Some("bytes=1-3,4-6")).is_err());
    }
}
