use std::env;
use std::time::Duration;

use anyhow::{Context, Result};

const LOOPBACK_NO_PROXY: &[&str] = &["127.0.0.1", "::1", "localhost"];

fn first_non_empty_env(keys: &[&str]) -> Option<String> {
    keys.iter()
        .filter_map(|k| env::var(k).ok())
        .map(|v| v.trim().to_owned())
        .find(|v| !v.is_empty())
}

pub fn proxy_from_env() -> Option<String> {
    first_non_empty_env(&[
        "HTTPS_PROXY",
        "https_proxy",
        "HTTP_PROXY",
        "http_proxy",
        "ALL_PROXY",
        "all_proxy",
    ])
}

fn merge_loopback_no_proxy(raw: Option<&str>) -> reqwest::NoProxy {
    let mut entries: Vec<String> = raw
        .unwrap_or("")
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
        .collect();
    if entries.iter().any(|e| e == "*") {
        return reqwest::NoProxy::from_string("*").expect("valid wildcard no_proxy");
    }
    for host in LOOPBACK_NO_PROXY {
        if !entries.iter().any(|e| e.eq_ignore_ascii_case(host)) {
            entries.push((*host).to_owned());
        }
    }
    reqwest::NoProxy::from_string(&entries.join(",")).expect("valid loopback no_proxy list")
}

fn no_proxy_from_env() -> reqwest::NoProxy {
    let raw = env::var("NO_PROXY")
        .ok()
        .filter(|v| !v.trim().is_empty())
        .or_else(|| env::var("no_proxy").ok().filter(|v| !v.trim().is_empty()));
    merge_loopback_no_proxy(raw.as_deref())
}

pub fn build_http_client() -> Result<reqwest::Client> {
    let mut builder = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(60))
        .user_agent(concat!("skyphone/", env!("CARGO_PKG_VERSION")));

    if let Some(proxy) = proxy_from_env() {
        let p = reqwest::Proxy::all(&proxy)
            .with_context(|| format!("invalid proxy URL in HTTPS_PROXY/HTTP_PROXY: {proxy}"))?
            .no_proxy(Some(no_proxy_from_env()));
        builder = builder.no_proxy().proxy(p);
    }

    builder.build().context("failed to build HTTP client")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loopback_entries_are_always_merged_unless_wildcard() {
        let raw: Option<String> = None;
        let none = merge_loopback_no_proxy(raw.as_deref());
        let debug = format!("{none:?}");
        assert!(debug.contains("127.0.0.1") && debug.contains("localhost"));

        let custom = merge_loopback_no_proxy(Some("example.com, 127.0.0.1"));
        let debug = format!("{custom:?}");
        assert!(debug.contains("example.com"));
        assert!(debug.contains("::1"));
        assert!(debug.contains("localhost"));

        let _wildcard = merge_loopback_no_proxy(Some("*"));
    }
}
