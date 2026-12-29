use anyhow::{Context, Result, ensure};
use regex::Regex;
use roxmltree::{Document, Node};
use std::{ops::Range, sync::LazyLock};
use url::Url;

pub static MARKER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"\$(Number|Time|RepresentationID|Bandwidth)(?:%0[0-9]{1,2}d)?\$").unwrap()
});
type Rewrite<'a> = dyn FnMut(&Url) -> Result<String> + 'a;
pub fn hls(input: &str, base: &Url, rewrite: &mut Rewrite<'_>) -> Result<String> {
    static URI: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"URI="([^"]+)""#).unwrap());
    static LEAK: LazyLock<Regex> = LazyLock::new(|| Regex::new("(?i)URI=|https?://").unwrap());
    ensure!(input.trim_start().starts_with("#EXTM3U"));
    let mut out = String::new();
    for (index, line) in input.split('\n').enumerate() {
        let line = line.trim();
        if index > 0 {
            out.push('\n');
        }
        if line.is_empty() {
            continue;
        }
        if !line.starts_with('#') {
            out.push_str(&rewrite(&base.join(line)?)?);
            continue;
        }
        if !line.starts_with("#EXT") {
            continue;
        }
        ensure!(!line.starts_with("#EXT-X-DEFINE") && !line.starts_with("#EXT-X-CONTENT-STEERING"));
        ensure!(!LEAK.is_match(&URI.replace_all(line, "")));
        let mut offset = 0;
        for cap in URI.captures_iter(line) {
            let value = cap.get(1).unwrap();
            out.push_str(&line[offset..value.start()]);
            out.push_str(&rewrite(&base.join(value.as_str())?)?);
            offset = value.end();
        }
        out.push_str(&line[offset..]);
    }
    Ok(out)
}
fn escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}
struct Dash<'a> {
    input: &'a str,
    origin: &'a Url,
    changes: Vec<(Range<usize>, String)>,
}
impl Dash<'_> {
    fn visit(
        &mut self,
        node: Node<'_, '_>,
        parent: &Url,
        depth: usize,
        rewrite: &mut Rewrite<'_>,
    ) -> Result<()> {
        ensure!(
            depth <= 48
                && !node
                    .attributes()
                    .any(|a| matches!(a.name(), "href" | "base"))
        );
        let children = node.children().filter(Node::is_element);
        let base = children
            .clone()
            .find(|n| n.tag_name().name() == "BaseURL")
            .and_then(|n| n.text())
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let target = if let Some(link) = base {
            parent.join(link)?
        } else {
            parent.clone()
        };
        for attr in node.attributes() {
            if matches!(
                attr.name(),
                "media" | "initialization" | "index" | "sourceURL" | "bitstreamSwitching"
            ) && !matches!(attr.value(), "true" | "false" | "")
            {
                self.changes.push((
                    attr.range_value(),
                    escape(&rewrite(&target.join(attr.value())?)?),
                ));
            }
        }
        if node.tag_name().name() == "Representation"
            && !children
                .clone()
                .any(|n| matches!(n.tag_name().name(), "SegmentList" | "SegmentTemplate"))
            && (base.is_some() || !target.as_str().ends_with('/'))
            && target != *self.origin
        {
            let element = &self.input[node.range()];
            let insert = format!("<BaseURL>{}</BaseURL>", escape(&rewrite(&target)?));
            if element.ends_with("/>") {
                let name = element[1..]
                    .split([' ', '/', '\t', '\r', '\n'])
                    .next()
                    .context("Invalid representation")?;
                let end = node.range().end;
                self.changes
                    .push((end - 2..end, format!(">{insert}</{name}>")));
            } else {
                let pos = node
                    .first_child()
                    .map(|c| c.range().start)
                    .or_else(|| element.rfind("</").map(|n| node.range().start + n))
                    .context("Invalid representation")?;
                self.changes.push((pos..pos, insert));
            }
        }
        for child in node.children() {
            if child.is_comment()
                || child.is_pi()
                || matches!(
                    child.tag_name().name(),
                    "BaseURL" | "Location" | "PatchLocation" | "UTCTiming" | "ContentSteering"
                )
            {
                self.changes.push((child.range(), String::new()));
            } else if child.is_element() {
                self.visit(child, &target, depth + 1, rewrite)?;
            }
        }
        Ok(())
    }
}
pub fn dash(input: &str, origin: &Url, rewrite: &mut Rewrite<'_>) -> Result<String> {
    let doc = Document::parse(input)?;
    let root = doc.root_element();
    ensure!(root.tag_name().name() == "MPD");
    let mut renderer = Dash {
        input,
        origin,
        changes: vec![],
    };
    renderer.visit(root, origin, 0, rewrite)?;
    let mut output = String::new();
    let mut pos = root.range().start;
    for (range, new) in renderer.changes {
        ensure!(pos <= range.start);
        output.push_str(&input[pos..range.start]);
        output.push_str(&new);
        pos = range.end;
    }
    output.push_str(&input[pos..root.range().end]);
    Ok(output)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn hides_references() {
        let origin = Url::parse("https://provider.invalid/key/master").unwrap();
        let mut rewrite = |_: &Url| Ok("https://relay.invalid/stream?a=1&b=2".to_owned());
        let text = hls(
            "#EXTM3U\n#EXT-X-KEY:URI=\"secret\"\nchunk.ts",
            &origin,
            &mut rewrite,
        )
        .unwrap();
        assert_eq!(text.matches("relay.invalid").count(), 2);
        assert!(hls("#EXTM3U\n#EXT-X-KEY:URI=secret", &origin, &mut rewrite).is_err());
        let xml=dash(r#"<MPD><BaseURL>video/</BaseURL><Location>secret</Location><Representation><SegmentTemplate media="$Number$.m4s"/></Representation><Representation><BaseURL>film.mp4</BaseURL></Representation></MPD>"#,&origin,&mut rewrite).unwrap();
        assert!(Document::parse(&xml).is_ok());
        assert_eq!(xml.matches("relay.invalid").count(), 2);
        assert!(!xml.contains("film.mp4"));
        assert!(dash("<!DOCTYPE a><MPD/>", &origin, &mut rewrite).is_err());
    }
}
