use crate::TIMEOUT;
use std::ptr;
use windows_sys::{
    Win32::Networking::WindowsWebServices::*,
    core::{BOOL, GUID},
};

pub(super) fn with_registration_options<T>(
    cancellation: &mut GUID,
    register: impl FnOnce(&WEBAUTHN_AUTHENTICATOR_MAKE_CREDENTIAL_OPTIONS) -> T,
) -> T {
    // bEnablePrf alone can leave hmac-secret out of the CTAP request to a roaming key.
    let mut enabled: BOOL = 1;
    let mut hmac_secret = WEBAUTHN_EXTENSION {
        pwszExtensionIdentifier: WEBAUTHN_EXTENSIONS_IDENTIFIER_HMAC_SECRET,
        cbExtension: size_of::<BOOL>() as u32,
        pvExtension: ptr::from_mut(&mut enabled).cast(),
    };
    register(&WEBAUTHN_AUTHENTICATOR_MAKE_CREDENTIAL_OPTIONS {
        dwVersion: WEBAUTHN_AUTHENTICATOR_MAKE_CREDENTIAL_OPTIONS_VERSION_6,
        dwTimeoutMilliseconds: TIMEOUT.as_millis() as u32,
        dwAuthenticatorAttachment: WEBAUTHN_AUTHENTICATOR_ATTACHMENT_CROSS_PLATFORM,
        Extensions: WEBAUTHN_EXTENSIONS {
            cExtensions: 1,
            pExtensions: &mut hmac_secret,
        },
        bRequireResidentKey: 1,
        bEnablePrf: 1,
        dwUserVerificationRequirement: WEBAUTHN_USER_VERIFICATION_REQUIREMENT_REQUIRED,
        dwAttestationConveyancePreference: WEBAUTHN_ATTESTATION_CONVEYANCE_PREFERENCE_NONE,
        pCancellationId: cancellation,
        ..Default::default()
    })
}

/// Windows can report hmac-secret creation separately from the PRF flag.
///
/// # Safety
/// For nonempty lists, non-null pointers must refer to the live WebAuthn array,
/// NUL-terminated identifiers and payloads of the reported sizes.
pub(super) unsafe fn enabled(data: &WEBAUTHN_CREDENTIAL_ATTESTATION) -> bool {
    if data.dwVersion >= WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_5 && data.bPrfEnabled != 0 {
        return true;
    }
    if data.dwVersion < WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_2
        || data.Extensions.cExtensions == 0
        || data.Extensions.pExtensions.is_null()
    {
        return false;
    }
    // SAFETY: The caller guarantees the array is live and contains cExtensions entries.
    let extensions = unsafe {
        std::slice::from_raw_parts(
            data.Extensions.pExtensions,
            data.Extensions.cExtensions as usize,
        )
    };
    extensions.iter().any(|ext| {
        let id = ext.pwszExtensionIdentifier;
        !id.is_null()
            && !ext.pvExtension.is_null()
            && ext.cbExtension as usize == size_of::<BOOL>()
            && "hmac-secret\0".encode_utf16().enumerate().all(|(i, unit)| {
                // SAFETY: Comparison stops at the first mismatch or the terminating NUL.
                unsafe { *id.add(i) == unit }
            })
            // SAFETY: The live payload has the exact size of a Windows BOOL.
            && unsafe { ext.pvExtension.cast::<BOOL>().read_unaligned() != 0 }
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows_sys::core::w;

    #[test]
    fn registration_requests_prf_and_hmac_secret_with_verification() {
        let mut cancellation = GUID::default();
        let cancellation_id = ptr::from_mut(&mut cancellation);
        with_registration_options(&mut cancellation, |options| {
            assert_eq!(options.pCancellationId, cancellation_id);
            assert_eq!(
                options.dwVersion,
                WEBAUTHN_AUTHENTICATOR_MAKE_CREDENTIAL_OPTIONS_VERSION_6
            );
            assert_eq!(options.bEnablePrf, 1);
            assert_eq!(
                options.dwAuthenticatorAttachment,
                WEBAUTHN_AUTHENTICATOR_ATTACHMENT_CROSS_PLATFORM
            );
            assert_eq!(options.bRequireResidentKey, 1);
            assert_eq!(
                options.dwUserVerificationRequirement,
                WEBAUTHN_USER_VERIFICATION_REQUIREMENT_REQUIRED
            );
            assert_eq!(options.Extensions.cExtensions, 1);
            // SAFETY: The callback keeps the extension, its identifier and its BOOL live.
            let ext = unsafe { options.Extensions.pExtensions.as_ref() }.unwrap();
            assert_eq!(ext.cbExtension as usize, size_of::<BOOL>());
            // SAFETY: The payload points to the stack-allocated BOOL for this call.
            assert_eq!(unsafe { ext.pvExtension.cast::<BOOL>().as_ref() }, Some(&1));
            let mut data = WEBAUTHN_CREDENTIAL_ATTESTATION {
                dwVersion: WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_2,
                Extensions: options.Extensions,
                ..Default::default()
            };
            // SAFETY: MakeCredential uses the same live BOOL format for input and output.
            unsafe {
                assert!(enabled(&data));
                data.dwVersion = WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_1;
                assert!(!enabled(&data));
            }
        });
    }

    #[test]
    fn empty_or_null_extension_lists_do_not_enable_prf() {
        for (count, pointer) in [(0, ptr::dangling_mut::<u8>().cast()), (1, ptr::null_mut())] {
            let data = WEBAUTHN_CREDENTIAL_ATTESTATION {
                dwVersion: WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_5,
                Extensions: WEBAUTHN_EXTENSIONS {
                    cExtensions: count,
                    pExtensions: pointer,
                },
                ..Default::default()
            };
            // SAFETY: The only non-null pointer belongs to an empty list.
            assert!(!unsafe { enabled(&data) });
        }
    }

    #[test]
    fn prf_flag_requires_a_version_that_includes_it() {
        let mut data = WEBAUTHN_CREDENTIAL_ATTESTATION {
            dwVersion: WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_5,
            ..Default::default()
        };
        // SAFETY: No extension pointers are present.
        unsafe {
            assert!(!enabled(&data));
            data.bPrfEnabled = 1;
            assert!(enabled(&data));
            data.dwVersion = WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_4;
            assert!(!enabled(&data));
        }
    }

    #[test]
    fn only_an_explicit_hmac_secret_success_can_replace_the_flag() {
        // A Windows BOOL can represent true with any nonzero value.
        let mut yes: BOOL = -1;
        let mut no: BOOL = 0;
        let yes = ptr::from_mut(&mut yes).cast();
        let no = ptr::from_mut(&mut no).cast();
        let size = size_of::<BOOL>() as u32;
        for (name, len, value, expected) in [
            (w!("hmac-secret"), size, yes, true),
            (w!("hmac"), size, yes, false),
            (w!("hmac-secret-extra"), size, yes, false),
            (w!("rk"), size, yes, false),
            (ptr::null(), size, yes, false),
            (w!("hmac-secret"), 1, yes, false),
            (w!("hmac-secret"), size, ptr::null_mut(), false),
            (w!("hmac-secret"), size, no, false),
        ] {
            let ext = WEBAUTHN_EXTENSION {
                pwszExtensionIdentifier: name,
                cbExtension: len,
                pvExtension: value,
            };
            let mut extensions = [
                WEBAUTHN_EXTENSION {
                    pwszExtensionIdentifier: WEBAUTHN_EXTENSIONS_IDENTIFIER_CRED_BLOB,
                    cbExtension: size,
                    pvExtension: yes,
                },
                ext,
            ];
            let data = WEBAUTHN_CREDENTIAL_ATTESTATION {
                dwVersion: WEBAUTHN_CREDENTIAL_ATTESTATION_VERSION_5,
                Extensions: WEBAUTHN_EXTENSIONS {
                    cExtensions: extensions.len() as u32,
                    pExtensions: extensions.as_mut_ptr(),
                },
                ..Default::default()
            };
            // SAFETY: Non-null pointers refer to static identifiers and live BOOLs.
            assert_eq!(unsafe { enabled(&data) }, expected);
        }
    }
}
