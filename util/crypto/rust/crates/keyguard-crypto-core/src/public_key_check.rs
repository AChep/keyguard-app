//! The `public_key_check` operation: whether a public key is usable.

use prost::Message;

use crate::{
    ed25519, ml_kem,
    primitives::PrimitiveError,
    protocol::{PublicKeyCheckResult, PublicKeyKind},
    x25519,
};

/// Returns an encoded [`PublicKeyCheckResult`].
pub(crate) fn check(kind: i32, public_key: &[u8]) -> Result<Vec<u8>, PrimitiveError> {
    let usable = match PublicKeyKind::try_from(kind) {
        Ok(PublicKeyKind::Ed25519) => ed25519::is_usable_public_key(public_key),
        Ok(PublicKeyKind::X25519) => x25519::is_usable_public_key(public_key),
        Ok(PublicKeyKind::MlKem1024) => ml_kem::is_usable_public_key(public_key),
        Ok(PublicKeyKind::Unspecified) | Err(_) => return Err(PrimitiveError::InvalidArgument),
    };
    Ok(PublicKeyCheckResult { usable }.encode_to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        protocol::{NativeErrorCode, PublicKeyCheckRequest, native_request},
        test_support::{bytes_value, hex, invoke, status},
    };

    fn usable(kind: PublicKeyKind, public_key: &[u8]) -> bool {
        let encoded = check(kind as i32, public_key).expect("check");
        PublicKeyCheckResult::decode(encoded.as_slice())
            .expect("result")
            .usable
    }

    /// The u-coordinates of small order, canonically encoded: 0 (order 2), 1
    /// (order 4), the two of order 8, and p - 1 (order 4 on the twist).
    /// Computed by an independent Python implementation (integers only) from
    /// the edwards25519 points of small order, u = (1 + y) / (1 - y), and the
    /// twist's point of order 4.
    const X25519_SMALL_ORDER: [&str; 5] = [
        "0000000000000000000000000000000000000000000000000000000000000000",
        "0100000000000000000000000000000000000000000000000000000000000000",
        "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
        "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    ];

    #[test]
    fn x25519_keys_of_small_order_are_not_usable() {
        // p = 2^255 - 19, little endian.
        let mut p = [0xff_u8; 32];
        p[0] = 0xed;
        p[31] = 0x7f;
        for u in X25519_SMALL_ORDER {
            let u = hex(u);
            assert!(!usable(PublicKeyKind::X25519, &u));
            // The same u with the ignored top bit set.
            let mut high = u.clone();
            high[31] |= 0x80;
            assert!(!usable(PublicKeyKind::X25519, &high));
        }
        // p and p + 1 reduce to 0 and 1.
        let mut p_plus_one = p;
        p_plus_one[0] += 1;
        for u in [p, p_plus_one] {
            assert!(!usable(PublicKeyKind::X25519, &u));
        }
        // RFC 7748, section 6.1: Alice's and Bob's public keys.
        for u in [
            "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a",
            "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f",
        ] {
            assert!(usable(PublicKeyKind::X25519, &hex(u)));
        }
        // The base point, u = 9, is of prime order.
        let mut nine = [0_u8; 32];
        nine[0] = 9;
        assert!(usable(PublicKeyKind::X25519, &nine));
        // Other bytes for the same point are not canonical: the top bit set,
        // and u = p + 9, which X25519 reduces to 9.
        let mut nine_high = nine;
        nine_high[31] |= 0x80;
        assert!(!usable(PublicKeyKind::X25519, &nine_high));
        let mut p_plus_nine = p;
        p_plus_nine[0] += 9;
        assert!(!usable(PublicKeyKind::X25519, &p_plus_nine));
        // p - 1, the largest canonical u, is of small order (above); p - 2
        // is canonical and not of small order.
        let mut p_minus_two = p;
        p_minus_two[0] -= 2;
        assert!(usable(PublicKeyKind::X25519, &p_minus_two));
        for length in [0, 31, 33] {
            assert!(!usable(PublicKeyKind::X25519, &vec![9; length]));
        }
    }

    #[test]
    fn each_kind_reaches_its_check() {
        // RFC 8032, section 7.1, TEST 1, and its point of order 2.
        let ed25519 = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        assert!(usable(PublicKeyKind::Ed25519, &ed25519));
        assert!(!usable(
            PublicKeyKind::Ed25519,
            &hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"),
        ));
        assert!(!usable(PublicKeyKind::MlKem1024, &ed25519));
        assert!(!usable(
            PublicKeyKind::MlKem1024,
            &[0xff; ml_kem::PUBLIC_KEY_BYTES]
        ));
        assert!(usable(
            PublicKeyKind::MlKem1024,
            &[0; ml_kem::PUBLIC_KEY_BYTES]
        ));
        assert_eq!(
            check(PublicKeyKind::Unspecified as i32, &ed25519),
            Err(PrimitiveError::InvalidArgument),
        );
        assert_eq!(check(99, &ed25519), Err(PrimitiveError::InvalidArgument));
    }

    #[test]
    fn dispatched_checks_report_their_codes() {
        let check = |kind: PublicKeyKind| {
            invoke(native_request::Operation::PublicKeyCheck(
                PublicKeyCheckRequest {
                    kind: kind as i32,
                    public_key: vec![0; 32],
                },
            ))
        };
        let response = check(PublicKeyKind::X25519);
        assert_eq!(
            status(&response),
            (NativeErrorCode::Ok as i32, "public_key_check"),
        );
        assert!(
            !PublicKeyCheckResult::decode(bytes_value(response).as_slice())
                .expect("result")
                .usable
        );
        let response = check(PublicKeyKind::Unspecified);
        assert_eq!(status(&response).0, NativeErrorCode::InvalidArgument as i32);
    }
}
