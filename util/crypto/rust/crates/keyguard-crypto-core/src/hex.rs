//! Hexadecimal byte strings used by the native formats.

/// Decode exactly two ASCII hex digits per byte, accepting either case.
pub(crate) fn decode(value: &str) -> Option<Vec<u8>> {
    if !value.len().is_multiple_of(2) {
        return None;
    }
    value
        .as_bytes()
        .as_chunks::<2>()
        .0
        .iter()
        .map(|pair| {
            let high = hex_nibble(pair[0])?;
            let low = hex_nibble(pair[1])?;
            Some((high << 4) | low)
        })
        .collect()
}

fn hex_nibble(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => Some(value - b'0'),
        b'a'..=b'f' => Some(value - b'a' + 10),
        b'A'..=b'F' => Some(value - b'A' + 10),
        _ => None,
    }
}

#[cfg(feature = "full")]
pub(crate) fn encode_upper(bytes: &[u8]) -> String {
    encode(bytes, b"0123456789ABCDEF")
}

#[cfg(test)]
pub(crate) fn encode_lower(bytes: &[u8]) -> String {
    encode(bytes, b"0123456789abcdef")
}

fn encode(bytes: &[u8], digits: &[u8; 16]) -> String {
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        output.push(char::from(digits[usize::from(byte >> 4)]));
        output.push(char::from(digits[usize::from(byte & 0x0f)]));
    }
    output
}

#[cfg(test)]
pub(crate) fn fixture(value: &str) -> Vec<u8> {
    decode(value).expect("test fixture must contain hex byte pairs")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepts_only_complete_ascii_pairs() {
        assert_eq!(decode(""), Some(vec![]));
        assert_eq!(decode("00aBfF"), Some(vec![0, 0xab, 0xff]));
        for invalid in ["a", "+f", "a ", "é", "０１", "zz"] {
            assert_eq!(decode(invalid), None);
        }
        let bytes: Vec<u8> = (0..=255).collect();
        assert_eq!(decode(&encode_lower(&bytes)), Some(bytes));
    }
}
