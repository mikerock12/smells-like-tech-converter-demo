use serde::{Deserialize, Serialize};
use std::net::IpAddr;

pub const MAX_REMOTE_BYTES: u64 = 64 * 1024 * 1024;
pub const MAX_REMOTE_REDIRECTS: u8 = 5;
pub const REMOTE_TIMEOUT_SECONDS: u64 = 20;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct RemotePolicy {
    pub url: String,
    pub max_bytes: u64,
    pub timeout_seconds: u64,
    pub max_redirects: u8,
    pub cookies: bool,
    pub automatic: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum RemoteError {
    InvalidMedia,
    PermissionDenied,
    ResourceLimit,
}

impl RemoteError {
    pub fn code(&self) -> &'static str {
        match self {
            Self::InvalidMedia => "InvalidMedia",
            Self::PermissionDenied => "PermissionDenied",
            Self::ResourceLimit => "ResourceLimit",
        }
    }
}

fn blocked_host(host: &str) -> bool {
    let host = host.trim_end_matches('.').to_ascii_lowercase();
    host == "localhost"
        || host.ends_with(".localhost")
        || host.ends_with(".local")
        || host.ends_with(".internal")
        || host == "metadata.google.internal"
}

fn blocked_v4(octets: [u8; 4]) -> bool {
    let [a, b, c, _] = octets;
    a == 0
        || a == 10
        || a == 127
        || a >= 224
        || (a == 100 && (64..=127).contains(&b))
        || (a == 169 && b == 254)
        || (a == 172 && (16..=31).contains(&b))
        || (a == 192 && b == 168)
        || (a == 192 && b == 0 && c == 0)
        || (a == 192 && b == 0 && c == 2)
        || (a == 198 && (b == 18 || b == 19))
        || (a == 198 && b == 51 && c == 100)
        || (a == 203 && b == 0 && c == 113)
}

fn blocked_v6(segments: [u16; 8]) -> bool {
    let unspecified = segments == [0; 8];
    let loopback = segments[..7] == [0; 7] && segments[7] == 1;
    let unique_local = segments[0] & 0xfe00 == 0xfc00;
    let link_local = segments[0] & 0xffc0 == 0xfe80;
    let multicast = segments[0] & 0xff00 == 0xff00;
    let mapped = segments[..5] == [0; 5] && segments[5] == 0xffff;
    unspecified
        || loopback
        || unique_local
        || link_local
        || multicast
        || (mapped
            && blocked_v4([
                (segments[6] >> 8) as u8,
                segments[6] as u8,
                (segments[7] >> 8) as u8,
                segments[7] as u8,
            ]))
}

pub fn public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => !blocked_v4(ip.octets()),
        IpAddr::V6(ip) => !blocked_v6(ip.segments()),
    }
}

fn valid_domain(host: &str) -> bool {
    let host = host.trim_end_matches('.');
    !blocked_host(host)
        && host.len() <= 253
        && host.split('.').all(|part| {
            !part.is_empty()
                && part.len() <= 63
                && !part.starts_with('-')
                && !part.ends_with('-')
                && part
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
        })
}

/// Validates a user-entered URL. Redirects and every resolved address must pass
/// through this function again before a socket is opened.
pub fn validate_remote(input: &str) -> Result<RemotePolicy, RemoteError> {
    if input.is_empty()
        || input.len() > 2048
        || input.bytes().any(|byte| byte <= 0x20 || byte == 0x7f)
    {
        return Err(RemoteError::InvalidMedia);
    }
    let (scheme, tail) = input.split_once("://").ok_or(RemoteError::InvalidMedia)?;
    if !matches!(scheme, "http" | "https") {
        return Err(RemoteError::PermissionDenied);
    }
    let authority = tail
        .split(['/', '?', '#'])
        .next()
        .ok_or(RemoteError::InvalidMedia)?;
    if authority.is_empty() || authority.contains('@') {
        return Err(RemoteError::PermissionDenied);
    }
    let (host, port) = if let Some(rest) = authority.strip_prefix('[') {
        let (address, port) = rest.split_once(']').ok_or(RemoteError::InvalidMedia)?;
        let port = match port {
            "" => None,
            value => Some(value.strip_prefix(':').ok_or(RemoteError::InvalidMedia)?),
        };
        (address, port)
    } else if let Some((host, port)) = authority.rsplit_once(':') {
        if host.contains(':') {
            return Err(RemoteError::InvalidMedia);
        }
        (host, Some(port))
    } else {
        (authority, None)
    };
    let port = match port {
        Some("") => return Err(RemoteError::InvalidMedia),
        Some(value) => value
            .parse::<u16>()
            .map_err(|_| RemoteError::InvalidMedia)?,
        None if scheme == "http" => 80,
        None => 443,
    };
    if port == 0 {
        return Err(RemoteError::InvalidMedia);
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        if !public_ip(ip) {
            return Err(RemoteError::PermissionDenied);
        }
    } else if !valid_domain(host) {
        return Err(RemoteError::PermissionDenied);
    }
    Ok(RemotePolicy {
        url: input.into(),
        max_bytes: MAX_REMOTE_BYTES,
        timeout_seconds: REMOTE_TIMEOUT_SECONDS,
        max_redirects: MAX_REMOTE_REDIRECTS,
        cookies: false,
        automatic: false,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn permits_only_explicit_public_http_sources() {
        for url in [
            "https://example.com/media.jxl",
            "http://8.8.8.8/audio.mp3",
            "https://[2606:4700:4700::1111]/x",
        ] {
            let policy = validate_remote(url).unwrap();
            assert!(!policy.cookies && !policy.automatic);
            assert_eq!(policy.max_bytes, MAX_REMOTE_BYTES);
        }
        for url in [
            "file:///etc/passwd",
            "http://127.0.0.1/x",
            "http://[::1]/x",
            "http://[::ffff:127.0.0.1]/x",
            "http://192.168.1.2/x",
            "http://169.254.169.254/latest",
            "http://localhost/x",
            "http://printer.local/x",
            "https://user:pass@example.com/x",
            "https://example.com:0/x",
            "https://exa mple.com/x",
        ] {
            assert!(validate_remote(url).is_err(), "aceitou {url}");
        }
    }

    #[test]
    fn rejects_non_global_addresses_on_every_dns_answer() {
        for ip in [
            "0.0.0.0",
            "10.0.0.1",
            "100.64.0.1",
            "127.0.0.1",
            "172.16.0.1",
            "192.168.0.1",
            "198.18.0.1",
            "224.0.0.1",
            "::",
            "::1",
            "fc00::1",
            "fe80::1",
        ] {
            assert!(!public_ip(ip.parse().unwrap()), "aceitou {ip}");
        }
        assert!(public_ip("1.1.1.1".parse().unwrap()));
        assert!(public_ip("2606:4700:4700::1111".parse().unwrap()));
    }
}
