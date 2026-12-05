//! Bounded RFC 7468 / RFC 1421 PEM container framing.
//!
//! Operates directly on raw bytes in a single linear pass so unterminated
//! `BEGIN` lines cannot cause quadratic scanning, non-UTF-8 preamble text does
//! not hide valid PEM blocks, CR-only/LF/CRLF line endings are handled
//! consistently, and temporary Base64 and decoded buffers stay zeroized on
//! every path.

use base64ct::{Base64, Encoding};
use zeroize::Zeroizing;

/// Largest PEM input accepted for inspection (matches attachment preview limit).
pub(super) const MAX_PEM_INPUT_BYTES: usize = 8 * 1024 * 1024;
/// Default and hard maximum number of PEM blocks inspected per request.
pub(super) const MAX_INSPECTED_BLOCKS: usize = 64;
/// Largest Base64-decoded body accepted for a single PEM block.
pub(super) const MAX_BLOCK_DECODED_BYTES: usize = 1024 * 1024;
/// Maximum number of RFC 1421 headers accepted per block.
const MAX_HEADERS_PER_BLOCK: usize = 16;
/// Maximum RFC 1421 header name length in bytes.
const MAX_HEADER_NAME_BYTES: usize = 64;
/// Maximum RFC 1421 header value length in bytes.
const MAX_HEADER_VALUE_BYTES: usize = 128;
/// Maximum PEM encapsulation label length in bytes.
const MAX_LABEL_BYTES: usize = 64;

const BEGIN_PREFIX: &[u8] = b"-----BEGIN ";
const END_PREFIX: &[u8] = b"-----END ";
const BOUNDARY_SUFFIX: &[u8] = b"-----";
const UTF8_BOM: &[u8] = &[0xEF, 0xBB, 0xBF];

/// Lookup result for an RFC 1421 header name within a single PEM block.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum HeaderLookup<'a> {
    Absent,
    Single(&'a str),
    Duplicate,
}

/// One framed PEM block with borrowed ASCII label/headers and zeroizing body.
pub(super) struct FramedPemBlock<'a> {
    /// Encapsulation label, e.g. `CERTIFICATE` or `PRIVATE KEY`.
    pub(super) label: &'a str,
    /// Optional RFC 1421 headers (`Name`, `Value`), borrowed directly from the input slice.
    pub(super) headers: Vec<(&'a str, &'a str)>,
    /// Base64-decoded body, or `None` if the Base64 payload was malformed or oversized.
    pub(super) body: Option<Zeroizing<Vec<u8>>>,
}

/// Output of framing an entire PEM document.
pub(super) struct FramedPemDocument<'a> {
    pub(super) blocks: Vec<FramedPemBlock<'a>>,
    pub(super) skipped_blocks: u32,
}

impl<'a> FramedPemBlock<'a> {
    /// Looks up an RFC 1421 header (ASCII case-insensitive), distinguishing
    /// absent, unique, and duplicate occurrences.
    pub(super) fn unique_header(&self, name: &str) -> HeaderLookup<'a> {
        let mut found = None;
        for &(key, value) in &self.headers {
            if key.eq_ignore_ascii_case(name) {
                if found.is_some() {
                    return HeaderLookup::Duplicate;
                }
                found = Some(value);
            }
        }
        match found {
            Some(value) => HeaderLookup::Single(value),
            None => HeaderLookup::Absent,
        }
    }
}

/// Scans `input` in a single linear pass for complete PEM blocks up to
/// `max_blocks` inspected entries.
///
/// An unterminated `BEGIN` block is abandoned as soon as a new `BEGIN` line or
/// mismatched `END` line is encountered so valid sibling blocks still parse and
/// scanning stays strictly O(n). Complete framed blocks beyond `max_blocks` are
/// counted in `skipped_blocks` without Base64-decoding their bodies.
pub(super) fn parse_blocks<'a>(input: &'a [u8], max_blocks: usize) -> FramedPemDocument<'a> {
    let bytes = input.strip_prefix(UTF8_BOM).unwrap_or(input);
    let cap = max_blocks.clamp(1, MAX_INSPECTED_BLOCKS);

    let mut blocks = Vec::new();
    let mut skipped_blocks: u32 = 0;
    let mut open: Option<(&'a [u8], usize)> = None;

    for (line_start, next_offset, raw_line) in lines(bytes) {
        let line = trim_ascii_whitespace(raw_line);
        if let Some(label) = parse_boundary_label(line, BEGIN_PREFIX) {
            open = Some((label, next_offset));
        } else if let Some((open_label, body_start)) = open
            && let Some(end_label) = parse_boundary_label(line, END_PREFIX)
        {
            open = None;
            if end_label != open_label {
                continue;
            }
            if blocks.len() >= cap {
                skipped_blocks = skipped_blocks.saturating_add(1);
                continue;
            }
            let mut headers = Vec::new();
            let body = decode_body(&bytes[body_start..line_start], &mut headers);
            blocks.push(FramedPemBlock {
                label: std::str::from_utf8(open_label).unwrap_or_default(),
                headers,
                body,
            });
        }
    }

    FramedPemDocument {
        blocks,
        skipped_blocks,
    }
}

/// Splits `bytes` into CR, LF, or CRLF terminated lines, yielding each line's
/// start offset, the offset just past its terminator, and its raw (untrimmed) slice.
fn lines(bytes: &[u8]) -> impl Iterator<Item = (usize, usize, &[u8])> {
    let mut offset = 0;
    std::iter::from_fn(move || {
        if offset >= bytes.len() {
            return None;
        }
        let start = offset;
        let end = bytes[start..]
            .iter()
            .position(|&b| b == b'\n' || b == b'\r')
            .map_or(bytes.len(), |idx| start + idx);
        offset = if bytes[end..].starts_with(b"\r\n") {
            end + 2
        } else {
            (end + 1).min(bytes.len())
        };
        Some((start, offset, &bytes[start..end]))
    })
}

fn is_blank(b: u8) -> bool {
    matches!(b, b' ' | b'\t')
}

fn trim_ascii_whitespace(line: &[u8]) -> &[u8] {
    let start = line
        .iter()
        .position(|&b| !is_blank(b))
        .unwrap_or(line.len());
    let end = line[start..]
        .iter()
        .rposition(|&b| !is_blank(b))
        .map_or(start, |idx| start + idx + 1);
    &line[start..end]
}

fn parse_boundary_label<'a>(line: &'a [u8], prefix: &[u8]) -> Option<&'a [u8]> {
    let rest = line.strip_prefix(prefix)?;
    let label = rest.strip_suffix(BOUNDARY_SUFFIX)?;
    if label.is_empty() || label.len() > MAX_LABEL_BYTES {
        return None;
    }
    // RFC 7468 §2 printable label characters (plus interior hyphen/space),
    // disallowing leading/trailing spaces or hyphens.
    if !label
        .iter()
        .all(|&b| (0x21..=0x7E).contains(&b) || b == b' ')
    {
        return None;
    }
    if matches!(label.first(), Some(b' ' | b'-')) || matches!(label.last(), Some(b' ' | b'-')) {
        return None;
    }
    Some(label)
}

/// Parses RFC 1421 headers into `headers` and decodes the Base64 body, or
/// returns `None` if the body is malformed or oversized.
fn decode_body<'a>(
    body_slice: &'a [u8],
    headers: &mut Vec<(&'a str, &'a str)>,
) -> Option<Zeroizing<Vec<u8>>> {
    let max_b64_bytes = (MAX_BLOCK_DECODED_BYTES / 3 + 2) * 4;

    // Pass 1: parse RFC 1421 headers (single-line, starting in column 0; folded
    // continuation lines are intentionally treated as malformed) and measure
    // exact Base64 byte length so we can allocate one fixed-capacity zeroizing
    // buffer with no reallocations.
    let mut b64_len = 0usize;
    let mut b64_start = None;
    let mut in_headers = true;
    for (line_start, _, raw_line) in lines(body_slice) {
        let line = trim_ascii_whitespace(raw_line);
        if line.is_empty() {
            if !headers.is_empty() {
                in_headers = false;
            }
            continue;
        }
        let indented = raw_line.first().is_some_and(|&b| is_blank(b));
        if in_headers
            && !indented
            && let Some(header) = parse_header_line(line)
        {
            if headers.len() >= MAX_HEADERS_PER_BLOCK {
                return None;
            }
            headers.push(header);
            continue;
        }
        in_headers = false;
        b64_start.get_or_insert(line_start);
        for &b in line.iter().filter(|&&b| !is_blank(b)) {
            b64_len += 1;
            if !b.is_ascii() || b64_len > max_b64_bytes {
                return None;
            }
        }
    }
    let b64_start = b64_start?;
    if b64_len == 0 || !b64_len.is_multiple_of(4) {
        return None;
    }

    // Pass 2: copy Base64 bytes into a preallocated zeroizing buffer and decode
    // directly into a preallocated zeroizing output buffer.
    let mut b64 = Zeroizing::new(Vec::with_capacity(b64_len));
    for (_, _, raw_line) in lines(&body_slice[b64_start..]) {
        b64.extend(raw_line.iter().copied().filter(|&b| !is_blank(b)));
    }

    let mut decoded = Zeroizing::new(vec![0u8; b64.len() / 4 * 3]);
    let decoded_len = Base64::decode(&b64, &mut decoded).ok()?.len();
    if decoded_len == 0 || decoded_len > MAX_BLOCK_DECODED_BYTES {
        return None;
    }
    decoded.truncate(decoded_len);
    Some(decoded)
}

fn parse_header_line(line: &[u8]) -> Option<(&str, &str)> {
    let colon = line.iter().position(|&b| b == b':')?;
    let name = trim_ascii_whitespace(&line[..colon]);
    let value = trim_ascii_whitespace(&line[colon + 1..]);
    if name.is_empty() || name.len() > MAX_HEADER_NAME_BYTES || value.len() > MAX_HEADER_VALUE_BYTES
    {
        return None;
    }
    if !name
        .iter()
        .all(|&b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
    {
        return None;
    }
    if !value.iter().all(|&b| b.is_ascii() && !b.is_ascii_control()) {
        return None;
    }
    Some((
        std::str::from_utf8(name).ok()?,
        std::str::from_utf8(value).ok()?,
    ))
}
