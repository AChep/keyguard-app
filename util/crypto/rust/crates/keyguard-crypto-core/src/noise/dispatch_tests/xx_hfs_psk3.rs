//! The tests of XXhfs+psk3, the pairing of native accounts, whose ML-KEM needs
//! `full`.

use super::*;
use crate::noise::XX_HFS_PSK3_HANDSHAKE_OVERHEAD_BYTES;

fn xx_hfs(initiator: bool, keys: &Keys, psk: &[u8]) -> u64 {
    open(
        NoisePattern::XxHfsPsk3,
        initiator,
        &keys.private,
        &[],
        psk,
        PROLOGUE,
    )
    .expect("XXhfs+psk3")
}

/// The lengths of its three messages with empty payloads (format, choice F34):
/// `-> e, e1`, `<- e, ee, ekem1, s, es`, `-> s, se, psk`. With a PSK, `e`
/// mixes the key at once, so `e1` and every payload travel encrypted.
const MESSAGE_LENGTHS: [usize; 3] = [
    KEY_BYTES + KEM + TAG_BYTES + TAG_BYTES,
    KEY_BYTES + KEM + TAG_BYTES + KEY_BYTES + TAG_BYTES + TAG_BYTES,
    KEY_BYTES + TAG_BYTES + TAG_BYTES,
];
const KEM: usize = crate::ml_kem::PUBLIC_KEY_BYTES;

#[test]
fn xx_hfs_psk3_round_trips_with_the_lengths_of_the_format() {
    assert_eq!(MESSAGE_LENGTHS, [1632, 1680, 64]);
    let (alice, bob) = (keys(), keys());
    let initiator = xx_hfs(true, &alice, &PSK);
    let responder = xx_hfs(false, &bob, &PSK);

    let first = write(initiator, b"").unwrap();
    assert_eq!(first.len(), MESSAGE_LENGTHS[0]);
    assert_eq!(read(responder, &first).unwrap(), b"");
    let second = write(responder, b"").unwrap();
    assert_eq!(second.len(), MESSAGE_LENGTHS[1]);
    assert_eq!(read(initiator, &second).unwrap(), b"");
    assert_eq!(status(initiator).unwrap().remote_static_key, bob.public);
    let third = write(initiator, b"").unwrap();
    assert_eq!(third.len(), MESSAGE_LENGTHS[2]);
    assert_eq!(read(responder, &third).unwrap(), b"");
    assert_eq!(status(responder).unwrap().remote_static_key, alice.public);
    assert_eq!(
        status(initiator).unwrap().handshake_hash,
        status(responder).unwrap().handshake_hash
    );

    let (initiator, responder) = into_transports(initiator, responder);
    assert_transports_talk(initiator, responder);
    assert_eq!(close(initiator), NativeErrorCode::Ok);
    assert_eq!(close(responder), NativeErrorCode::Ok);
}

#[test]
fn a_wrong_psk_fails_xx_hfs_psk3() {
    let (alice, bob) = (keys(), keys());
    let initiator = xx_hfs(true, &alice, &PSK);
    let responder = xx_hfs(false, &bob, &[0x24; PSK_BYTES]);
    // psk3 is mixed in at the end of the third message, so the first two pass
    // and the third fails.
    read(responder, &write(initiator, b"").unwrap()).unwrap();
    read(initiator, &write(responder, b"").unwrap()).unwrap();
    let third = write(initiator, b"").unwrap();
    assert_eq!(read(responder, &third), Err(AuthenticationFailed));
    assert_eq!(status(responder).err(), Some(InvalidSession));
    close(initiator);
    close(responder);
}

#[test]
fn xx_hfs_psk3_does_not_meet_xx_psk3() {
    // The protocol name is hashed first, and the lengths differ: a pairing of
    // one suite cannot finish with the other.
    let (alice, bob) = (keys(), keys());
    let initiator = xx_hfs(true, &alice, &PSK);
    let responder = xx(false, &bob, &PSK);
    let first = write(initiator, b"").unwrap();
    assert!(read(responder, &first).is_err());
    close(initiator);
    close(responder);
}

#[test]
fn a_changed_ml_kem_part_fails_xx_hfs_psk3() {
    // The first message carries the encapsulation key, the second the
    // ciphertext; both right after the 32-byte ephemeral key.
    for tamper_first in [true, false] {
        let (alice, bob) = (keys(), keys());
        let initiator = xx_hfs(true, &alice, &PSK);
        let responder = xx_hfs(false, &bob, &PSK);
        let mut first = write(initiator, b"").unwrap();
        if tamper_first {
            first[KEY_BYTES + 7] ^= 1;
            assert_eq!(read(responder, &first), Err(AuthenticationFailed));
        } else {
            read(responder, &first).unwrap();
            let mut second = write(responder, b"").unwrap();
            second[KEY_BYTES + 7] ^= 1;
            assert_eq!(read(initiator, &second), Err(AuthenticationFailed));
        }
        close(initiator);
        close(responder);
    }
}

#[test]
fn xx_hfs_psk3_rejects_invalid_arguments() {
    let (alice, bob) = (keys(), keys());
    let key = alice.private.as_slice();
    let remote = bob.public.as_slice();
    assert_opens_are_rejected(&[
        (NoisePattern::XxHfsPsk3, &key[..31], &[], &PSK, PROLOGUE),
        (NoisePattern::XxHfsPsk3, key, remote, &PSK, PROLOGUE),
        (NoisePattern::XxHfsPsk3, key, &[], &[], PROLOGUE),
        (NoisePattern::XxHfsPsk3, key, &[], &PSK[..31], PROLOGUE),
    ]);
}

#[test]
fn xx_hfs_psk3_payloads_fit_its_largest_message() {
    let largest = MAX_MESSAGE_BYTES - XX_HFS_PSK3_HANDSHAKE_OVERHEAD_BYTES;
    assert_eq!(largest, 63_855);
    let (alice, bob) = (keys(), keys());
    let initiator = xx_hfs(true, &alice, &PSK);
    let responder = xx_hfs(false, &bob, &PSK);
    assert_eq!(
        write(initiator, &vec![0; largest + 1]),
        Err(InvalidArgument)
    );
    read(responder, &write(initiator, b"").unwrap()).unwrap();
    // The second message carries the most besides its payload.
    let second = write(responder, &vec![7; largest]).unwrap();
    assert_eq!(second.len(), MAX_MESSAGE_BYTES);
    assert_eq!(read(initiator, &second).unwrap(), vec![7; largest]);
    close(initiator);
    close(responder);
}
