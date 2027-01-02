@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoOneOf
import kotlinx.serialization.protobuf.ProtoPacked
import kotlinx.serialization.protobuf.ProtoType

@Serializable
internal data class NativeRequestProto(
    @ProtoNumber(1)
    val protocolVersion: Int,
    @ProtoOneOf
    val operation: NativeRequestOperationProto,
)

@Serializable
internal sealed interface NativeRequestOperationProto

@Serializable
@SerialName("hkdf_sha256")
internal data class HkdfSha256OperationProto(
    @ProtoNumber(10)
    val value: HkdfSha256RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("pbkdf2_sha256")
internal data class Pbkdf2Sha256OperationProto(
    @ProtoNumber(11)
    val value: Pbkdf2Sha256RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("argon2")
internal data class Argon2OperationProto(
    @ProtoNumber(12)
    val value: Argon2RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("random_bytes")
internal data class RandomBytesOperationProto(
    @ProtoNumber(13)
    val value: RandomBytesRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("hmac")
internal data class HmacOperationProto(
    @ProtoNumber(15)
    val value: HmacRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("digest")
internal data class DigestOperationProto(
    @ProtoNumber(16)
    val value: DigestRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("aes_ecb_no_padding_encrypt")
internal data class AesEcbNoPaddingEncryptOperationProto(
    @ProtoNumber(17)
    val value: AesEcbNoPaddingEncryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7")
internal data class AesCbcPkcs7OperationProto(
    @ProtoNumber(18)
    val value: AesCbcPkcs7RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7_hmac_sha256_encrypt")
internal data class AesCbcPkcs7HmacSha256EncryptOperationProto(
    @ProtoNumber(45)
    val value: AesCbcPkcs7HmacSha256EncryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7_hmac_sha256_decrypt")
internal data class AesCbcPkcs7HmacSha256DecryptOperationProto(
    @ProtoNumber(46)
    val value: AesCbcPkcs7HmacSha256DecryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("aes_ecb_no_padding_transform")
internal data class AesEcbNoPaddingTransformOperationProto(
    @ProtoNumber(20)
    val value: AesEcbNoPaddingTransformRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("stream_cipher_xor_at_offset")
internal data class StreamCipherXorAtOffsetOperationProto(
    @ProtoNumber(21)
    val value: StreamCipherXorAtOffsetRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("rsa_oaep_encrypt")
internal data class RsaOaepEncryptOperationProto(
    @ProtoNumber(23)
    val value: RsaOaepEncryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("rsa_oaep_decrypt")
internal data class RsaOaepDecryptOperationProto(
    @ProtoNumber(24)
    val value: RsaOaepDecryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("rsa_pkcs8_to_spki")
internal data class RsaPkcs8ToSpkiOperationProto(
    @ProtoNumber(25)
    val value: RsaPkcs8ToSpkiRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_agent_tcp_chacha20_poly1305")
internal data class SshAgentTcpChaCha20Poly1305OperationProto(
    @ProtoNumber(26)
    val value: SshAgentTcpChaCha20Poly1305RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_key_generate")
internal data class SshKeyGenerateOperationProto(
    @ProtoNumber(27)
    val value: SshKeyGenerateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_key_parse")
internal data class SshKeyParseOperationProto(
    @ProtoNumber(28)
    val value: SshKeyParseRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_key_describe")
internal data class SshKeyDescribeOperationProto(
    @ProtoNumber(29)
    val value: SshKeyDescribeRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_private_key_rsa_bits")
internal data class SshPrivateKeyRsaBitsOperationProto(
    @ProtoNumber(30)
    val value: SshPrivateKeyRsaBitsRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_agent_sign")
internal data class SshAgentSignOperationProto(
    @ProtoNumber(32)
    val value: SshAgentSignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_private_key_import")
internal data class SshPrivateKeyImportOperationProto(
    @ProtoNumber(33)
    val value: SshPrivateKeyImportRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_key_export_cxf")
internal data class SshKeyExportCxfOperationProto(
    @ProtoNumber(51)
    val value: SshKeyExportCxfRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_public_key_decode")
internal data class SshPublicKeyDecodeOperationProto(
    @ProtoNumber(52)
    val value: SshPublicKeyDecodeRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ssh_certificate_describe")
internal data class SshCertificateDescribeOperationProto(
    @ProtoNumber(61)
    val value: SshCertificateDescribeRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ed25519_key_generate")
internal data class Ed25519KeyGenerateOperationProto(
    @ProtoNumber(68)
    val value: Ed25519KeyGenerateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ed25519_sign")
internal data class Ed25519SignOperationProto(
    @ProtoNumber(69)
    val value: Ed25519SignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ed25519_verify")
internal data class Ed25519VerifyOperationProto(
    @ProtoNumber(70)
    val value: Ed25519VerifyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_key_pair")
internal data class NoiseKeyPairOperationProto(
    @ProtoNumber(71)
    val value: NoiseKeyPairRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_handshake_write")
internal data class NoiseHandshakeWriteOperationProto(
    @ProtoNumber(72)
    val value: NoiseHandshakeWriteRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_handshake_read")
internal data class NoiseHandshakeReadOperationProto(
    @ProtoNumber(73)
    val value: NoiseHandshakeReadRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_handshake_status")
internal data class NoiseHandshakeStatusOperationProto(
    @ProtoNumber(74)
    val value: NoiseHandshakeStatusRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_into_transport")
internal data class NoiseIntoTransportOperationProto(
    @ProtoNumber(75)
    val value: NoiseIntoTransportRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_transport_write")
internal data class NoiseTransportWriteOperationProto(
    @ProtoNumber(76)
    val value: NoiseTransportWriteRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("noise_transport_read")
internal data class NoiseTransportReadOperationProto(
    @ProtoNumber(77)
    val value: NoiseTransportReadRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("x25519_agree")
internal data class X25519AgreeOperationProto(
    @ProtoNumber(78)
    val value: X25519AgreeRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_kem_key_generate")
internal data class MlKemKeyGenerateOperationProto(
    @ProtoNumber(79)
    val value: MlKemKeyGenerateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_kem_encapsulate")
internal data class MlKemEncapsulateOperationProto(
    @ProtoNumber(80)
    val value: MlKemEncapsulateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_kem_decapsulate")
internal data class MlKemDecapsulateOperationProto(
    @ProtoNumber(81)
    val value: MlKemDecapsulateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("xchacha20_poly1305")
internal data class XChaCha20Poly1305OperationProto(
    @ProtoNumber(83)
    val value: XChaCha20Poly1305RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_enc_string_open")
internal data class BitwardenEncStringOpenOperationProto(
    @ProtoNumber(84)
    val value: BitwardenEncStringOpenRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_enc_string_seal")
internal data class BitwardenEncStringSealOperationProto(
    @ProtoNumber(85)
    val value: BitwardenEncStringSealRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_data_envelope_open")
internal data class BitwardenDataEnvelopeOpenOperationProto(
    @ProtoNumber(86)
    val value: BitwardenDataEnvelopeOpenRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_data_envelope_seal")
internal data class BitwardenDataEnvelopeSealOperationProto(
    @ProtoNumber(87)
    val value: BitwardenDataEnvelopeSealRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_key_inspect")
internal data class BitwardenKeyInspectOperationProto(
    @ProtoNumber(88)
    val value: BitwardenKeyInspectRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("bitwarden_account_state_verify")
internal data class BitwardenAccountStateVerifyOperationProto(
    @ProtoNumber(89)
    val value: BitwardenAccountStateVerifyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ed25519_public_key")
internal data class Ed25519PublicKeyOperationProto(
    @ProtoNumber(90)
    val value: Ed25519PublicKeyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_kem_key_from_seed")
internal data class MlKemKeyFromSeedOperationProto(
    @ProtoNumber(91)
    val value: MlKemKeyFromSeedRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("public_key_check")
internal data class PublicKeyCheckOperationProto(
    @ProtoNumber(92)
    val value: PublicKeyCheckRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("x25519_ml_kem_seal")
internal data class X25519MlKemSealOperationProto(
    @ProtoNumber(93)
    val value: X25519MlKemSealRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("x25519_ml_kem_open")
internal data class X25519MlKemOpenOperationProto(
    @ProtoNumber(94)
    val value: X25519MlKemOpenRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("password_wrap")
internal data class PasswordWrapOperationProto(
    @ProtoNumber(95)
    val value: PasswordWrapRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("password_unwrap")
internal data class PasswordUnwrapOperationProto(
    @ProtoNumber(96)
    val value: PasswordUnwrapRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_public_key_from_seed")
internal data class MlDsaPublicKeyFromSeedOperationProto(
    @ProtoNumber(97)
    val value: MlDsaPublicKeyFromSeedRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_sign")
internal data class MlDsaSignOperationProto(
    @ProtoNumber(98)
    val value: MlDsaSignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_verify")
internal data class MlDsaVerifyOperationProto(
    @ProtoNumber(99)
    val value: MlDsaVerifyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_65_public_key_from_seed")
internal data class MlDsa65PublicKeyFromSeedOperationProto(
    @ProtoNumber(102)
    val value: MlDsaPublicKeyFromSeedRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_65_sign")
internal data class MlDsa65SignOperationProto(
    @ProtoNumber(103)
    val value: MlDsaSignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("ml_dsa_65_verify")
internal data class MlDsa65VerifyOperationProto(
    @ProtoNumber(104)
    val value: MlDsaVerifyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("passkey_key_generate")
internal data class PasskeyKeyGenerateOperationProto(
    @ProtoNumber(48)
    val value: PasskeyKeyGenerateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("passkey_key_inspect")
internal data class PasskeyKeyInspectOperationProto(
    @ProtoNumber(49)
    val value: PasskeyKeyInspectRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("passkey_sign")
internal data class PasskeySignOperationProto(
    @ProtoNumber(50)
    val value: PasskeySignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_public_key_parse")
internal data class OpenPgpPublicKeyParseOperationProto(
    @ProtoNumber(34)
    val value: OpenPgpPublicKeyParseRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_verify")
internal data class OpenPgpVerifyOperationProto(
    @ProtoNumber(35)
    val value: OpenPgpVerifyRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_metadata_resolve")
internal data class OpenPgpMetadataResolveOperationProto(
    @ProtoNumber(36)
    val value: OpenPgpMetadataResolveRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_key_generate")
internal data class OpenPgpKeyGenerateOperationProto(
    @ProtoNumber(37)
    val value: OpenPgpKeyGenerateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_key_import")
internal data class OpenPgpKeyImportOperationProto(
    @ProtoNumber(38)
    val value: OpenPgpKeyImportRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_sign")
internal data class OpenPgpSignOperationProto(
    @ProtoNumber(39)
    val value: OpenPgpSignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_encrypt")
internal data class OpenPgpEncryptOperationProto(
    @ProtoNumber(40)
    val value: OpenPgpEncryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_decrypt")
internal data class OpenPgpDecryptOperationProto(
    @ProtoNumber(41)
    val value: OpenPgpDecryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_expiration_update")
internal data class OpenPgpExpirationUpdateOperationProto(
    @ProtoNumber(42)
    val value: OpenPgpExpirationUpdateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_user_id_revocation")
internal data class OpenPgpUserIdRevocationOperationProto(
    @ProtoNumber(54)
    val value: OpenPgpUserIdRevocationRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_user_id_replacement")
internal data class OpenPgpUserIdReplacementOperationProto(
    @ProtoNumber(55)
    val value: OpenPgpUserIdReplacementRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_certificate_material_reconcile_v2")
internal data class OpenPgpCertificateMaterialReconcileV2OperationProto(
    @ProtoNumber(57)
    val value: OpenPgpCertificateMaterialReconcileV2RequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_user_id_certification_evaluate")
internal data class OpenPgpUserIdCertificationEvaluateOperationProto(
    @ProtoNumber(58)
    val value: OpenPgpUserIdCertificationEvaluateRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_stream_drain")
internal data class OpenPgpStreamDrainOperationProto(
    @ProtoNumber(59)
    val value: OpenPgpStreamDrainRequestProto,
) : NativeRequestOperationProto

@Serializable
internal data class OpenPgpStreamDrainRequestProto(
    @ProtoNumber(1)
    val handle: Long,
)

@Serializable
@SerialName("open_pgp_agent_sign")
internal data class OpenPgpAgentSignOperationProto(
    @ProtoNumber(43)
    val value: OpenPgpAgentSignRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_agent_decrypt")
internal data class OpenPgpAgentDecryptOperationProto(
    @ProtoNumber(44)
    val value: OpenPgpAgentDecryptRequestProto,
) : NativeRequestOperationProto

@Serializable
@SerialName("open_pgp_ssh_key_export")
internal data class OpenPgpSshKeyExportOperationProto(
    @ProtoNumber(105)
    val value: OpenPgpSshKeyExportRequestProto,
) : NativeRequestOperationProto

@Serializable
internal data class OpenPgpSshKeyExportRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val componentFingerprint: String,
)

@Serializable
internal data class NativeStreamOpenRequestProto(
    @ProtoNumber(1)
    val protocolVersion: Int,
    @ProtoOneOf
    val operation: NativeStreamOpenOperationProto,
)

@Serializable
internal sealed interface NativeStreamOpenOperationProto

@Serializable
@SerialName("noise_handshake")
internal data class NoiseHandshakeStreamOpenOperationProto(
    @ProtoNumber(23)
    val value: NoiseHandshakeStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("digest")
internal data class DigestStreamOpenOperationProto(
    @ProtoNumber(11)
    val value: DigestStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("hmac")
internal data class HmacStreamOpenOperationProto(
    @ProtoNumber(12)
    val value: HmacStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7")
internal data class AesCbcPkcs7StreamOpenOperationProto(
    @ProtoNumber(13)
    val value: AesCbcPkcs7StreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("twofish_cbc_pkcs7")
internal data class TwofishCbcPkcs7StreamOpenOperationProto(
    @ProtoNumber(14)
    val value: TwofishCbcPkcs7StreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_detached_verify")
internal data class OpenPgpDetachedVerifyStreamOpenOperationProto(
    @ProtoNumber(15)
    val value: OpenPgpDetachedVerifyStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_detached_sign")
internal data class OpenPgpDetachedSignStreamOpenOperationProto(
    @ProtoNumber(16)
    val value: OpenPgpDetachedSignStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_encrypt")
internal data class OpenPgpEncryptStreamOpenOperationProto(
    @ProtoNumber(17)
    val value: OpenPgpEncryptStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_decrypt")
internal data class OpenPgpDecryptStreamOpenOperationProto(
    @ProtoNumber(18)
    val value: OpenPgpDecryptStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7_hmac_sha256_encrypt")
internal data class AesCbcPkcs7HmacSha256EncryptStreamOpenOperationProto(
    @ProtoNumber(19)
    val value: AesCbcPkcs7HmacSha256EncryptStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("aes_cbc_pkcs7_hmac_sha256_decrypt")
internal data class AesCbcPkcs7HmacSha256DecryptStreamOpenOperationProto(
    @ProtoNumber(20)
    val value: AesCbcPkcs7HmacSha256DecryptStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_clear_sign")
internal data class OpenPgpClearSignStreamOpenOperationProto(
    @ProtoNumber(21)
    val value: OpenPgpClearSignStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_clear_verify")
internal data class OpenPgpClearVerifyStreamOpenOperationProto(
    @ProtoNumber(22)
    val value: OpenPgpClearVerifyStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
@SerialName("open_pgp_detached_sign_with_metadata")
internal data class OpenPgpDetachedSignWithMetadataStreamOpenOperationProto(
    @ProtoNumber(24)
    val value: OpenPgpDetachedSignStreamOpenRequestProto,
) : NativeStreamOpenOperationProto

@Serializable
internal data class DigestStreamOpenRequestProto(
    @ProtoNumber(1)
    val algorithm: HashAlgorithmProto,
)

@Serializable
internal data class HmacStreamOpenRequestProto(
    @ProtoNumber(1)
    val algorithm: HashAlgorithmProto,
    @ProtoNumber(2)
    val key: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7StreamOpenRequestProto(
    @ProtoNumber(1)
    val direction: CipherDirectionProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7HmacSha256EncryptStreamOpenRequestProto(
    @ProtoNumber(1)
    val encryptionKey: ByteArray,
    @ProtoNumber(2)
    val macKey: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7HmacSha256DecryptStreamOpenRequestProto(
    @ProtoNumber(1)
    val encryptionKey: ByteArray,
    @ProtoNumber(2)
    val macKey: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
    @ProtoNumber(4)
    val expectedMac: ByteArray,
)

@Serializable
internal data class TwofishCbcPkcs7StreamOpenRequestProto(
    @ProtoNumber(1)
    val direction: CipherDirectionProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
)

@Serializable
internal data class HkdfSha256RequestProto(
    @ProtoNumber(1)
    val seed: ByteArray,
    @ProtoNumber(2)
    val salt: ByteArray? = null,
    @ProtoNumber(3)
    val info: ByteArray? = null,
    @ProtoNumber(4)
    val length: Int,
)

@Serializable
internal data class Pbkdf2Sha256RequestProto(
    @ProtoNumber(1)
    val seed: ByteArray,
    @ProtoNumber(2)
    val salt: ByteArray,
    @ProtoNumber(3)
    val iterations: Int,
    @ProtoNumber(4)
    val length: Int,
)

@Serializable
internal enum class Argon2ModeProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    D,

    @ProtoNumber(2)
    I,

    @ProtoNumber(3)
    ID,
}

@Serializable
internal data class Argon2RequestProto(
    @ProtoNumber(1)
    val mode: Argon2ModeProto,
    @ProtoNumber(2)
    val seed: ByteArray,
    @ProtoNumber(3)
    val salt: ByteArray,
    @ProtoNumber(4)
    val iterations: Int,
    @ProtoNumber(5)
    val memoryKib: Int,
    @ProtoNumber(6)
    val parallelism: Int,
    @ProtoNumber(7)
    val length: Int,
    @ProtoNumber(8)
    val version: Int = 0,
    @ProtoNumber(9)
    val secret: ByteArray? = null,
    @ProtoNumber(10)
    val associatedData: ByteArray? = null,
)

@Serializable
internal data class RandomBytesRequestProto(
    @ProtoNumber(1)
    val length: Int,
)

@Serializable
internal enum class HashAlgorithmProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    SHA1,

    @ProtoNumber(2)
    SHA256,

    @ProtoNumber(3)
    SHA512,

    @ProtoNumber(4)
    MD5,
}

@Serializable
internal data class HmacRequestProto(
    @ProtoNumber(1)
    val algorithm: HashAlgorithmProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val data: ByteArray,
)

@Serializable
internal data class DigestRequestProto(
    @ProtoNumber(1)
    val algorithm: HashAlgorithmProto,
    @ProtoNumber(2)
    val data: ByteArray,
)

@Serializable
internal data class AesEcbNoPaddingEncryptRequestProto(
    @ProtoNumber(1)
    val key: ByteArray,
    @ProtoNumber(2)
    val data: ByteArray,
)

@Serializable
internal data class AesEcbNoPaddingTransformRequestProto(
    @ProtoNumber(1)
    val key: ByteArray,
    @ProtoNumber(2)
    val data: ByteArray,
    @ProtoNumber(3)
    val rounds: Int,
)

@Serializable
internal enum class CipherDirectionProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    ENCRYPT,

    @ProtoNumber(2)
    DECRYPT,
}

@Serializable
internal data class AesCbcPkcs7RequestProto(
    @ProtoNumber(1)
    val direction: CipherDirectionProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
    @ProtoNumber(4)
    val data: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7HmacSha256EncryptRequestProto(
    @ProtoNumber(1)
    val encryptionKey: ByteArray,
    @ProtoNumber(2)
    val macKey: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
    @ProtoNumber(4)
    val plaintext: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7HmacSha256EncryptResultProto(
    @ProtoNumber(1)
    val ciphertext: ByteArray,
    @ProtoNumber(2)
    val mac: ByteArray,
)

@Serializable
internal data class AesCbcPkcs7HmacSha256DecryptRequestProto(
    @ProtoNumber(1)
    val encryptionKey: ByteArray,
    @ProtoNumber(2)
    val macKey: ByteArray,
    @ProtoNumber(3)
    val iv: ByteArray,
    @ProtoNumber(4)
    val ciphertext: ByteArray,
    @ProtoNumber(5)
    val expectedMac: ByteArray,
)

@Serializable
internal enum class StreamCipherAlgorithmProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    SALSA20,

    @ProtoNumber(2)
    CHACHA20,
}

@Serializable
internal data class StreamCipherXorAtOffsetRequestProto(
    @ProtoNumber(1)
    val algorithm: StreamCipherAlgorithmProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val nonce: ByteArray,
    @ProtoNumber(4)
    val offset: Long,
    @ProtoNumber(5)
    val data: ByteArray,
)

@Serializable
internal enum class RsaOaepHashProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    SHA1,

    @ProtoNumber(2)
    SHA256,
}

@Serializable
internal data class RsaOaepDecryptRequestProto(
    @ProtoNumber(1)
    val hash: RsaOaepHashProto,
    @ProtoNumber(2)
    val privateKeyPkcs8: ByteArray,
    @ProtoNumber(3)
    val ciphertext: ByteArray,
)

@Serializable
internal data class RsaOaepEncryptRequestProto(
    @ProtoNumber(1)
    val hash: RsaOaepHashProto,
    @ProtoNumber(2)
    val publicKeySpki: ByteArray,
    @ProtoNumber(3)
    val plaintext: ByteArray,
)

@Serializable
internal data class RsaPkcs8ToSpkiRequestProto(
    @ProtoNumber(1)
    val privateKeyPkcs8: ByteArray,
)

@Serializable
internal data class SshAgentTcpChaCha20Poly1305RequestProto(
    @ProtoNumber(1)
    val direction: CipherDirectionProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val nonce: ByteArray,
    @ProtoNumber(4)
    val header: ByteArray,
    @ProtoNumber(5)
    val payload: ByteArray,
)

@Serializable
internal enum class SshKeyTypeProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    RSA,

    @ProtoNumber(2)
    ED25519,

    @ProtoNumber(3)
    MLDSA44_ED25519,

    @ProtoNumber(4)
    ECDSA_P256,

    @ProtoNumber(5)
    ECDSA_P384,

    @ProtoNumber(6)
    ECDSA_P521,
}

@Serializable
internal data class SshKeyGenerateRequestProto(
    @ProtoNumber(1)
    val type: SshKeyTypeProto,
    @ProtoNumber(2)
    val rsaBits: Int = 0,
)

@Serializable
internal data class SshKeyParseRequestProto(
    @ProtoNumber(1)
    val privateKeyPem: String,
    @ProtoNumber(2)
    val publicKeyOpenSsh: String,
)

@Serializable
internal data class SshKeyDescribeRequestProto(
    @ProtoNumber(1)
    val type: SshKeyTypeProto,
    @ProtoNumber(2)
    val privateKey: ByteArray,
    @ProtoNumber(3)
    val publicKey: ByteArray,
)

@Serializable
internal data class SshPrivateKeyRsaBitsRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
)

@Serializable
internal data class SshAgentSignRequestProto(
    @ProtoNumber(1)
    val privateKeyPem: String,
    @ProtoNumber(2)
    val publicKeyOpenSsh: String? = null,
    @ProtoNumber(3)
    val data: ByteArray,
    @ProtoNumber(4)
    val flags: Int,
)

@Serializable
internal data class SshPrivateKeyImportRequestProto(
    @ProtoNumber(1)
    val content: ByteArray,
    @ProtoNumber(2)
    val passphraseUtf8: ByteArray? = null,
)

@Serializable
internal data class SshKeyExportCxfRequestProto(
    @ProtoNumber(1)
    val privateKeyPem: String,
    @ProtoNumber(2)
    val publicKeyOpenSsh: String,
)

@Serializable
internal data class SshKeyExportCxfResultProto(
    @ProtoNumber(1)
    val type: SshKeyTypeProto,
    @ProtoNumber(2)
    val privateKeyPkcs8: ByteArray,
)

@Serializable
internal data class SshPublicKeyDecodeRequestProto(
    @ProtoNumber(1)
    val publicKeyOpenSsh: String,
)

@Serializable
internal data class SshPublicKeyDecodeResultProto(
    @ProtoNumber(1)
    val type: SshKeyTypeProto,
    @ProtoNumber(2)
    val spkiDer: ByteArray,
)

@Serializable
internal data class SshCertificateDescribeRequestProto(
    @ProtoNumber(1)
    val certificateOpenSsh: String,
    @ProtoNumber(2)
    val publicKeyOpenSsh: String? = null,
)

@Serializable
internal enum class SshCertificateTypeProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    USER,

    @ProtoNumber(2)
    HOST,
}

@Serializable
internal data class SshCertificateOptionProto(
    @ProtoNumber(1)
    val name: String = "",
    @ProtoNumber(2)
    val value: String = "",
)

@Serializable
internal data class SshCertificateDescriptionProto(
    @ProtoNumber(1)
    val type: SshCertificateTypeProto = SshCertificateTypeProto.UNSPECIFIED,
    @ProtoNumber(2)
    val keyId: String = "",
    @ProtoNumber(3)
    val serial: Long = 0L,
    @ProtoNumber(4)
    val principals: List<String> = emptyList(),
    @ProtoNumber(5)
    val validAfter: Long = 0L,
    @ProtoNumber(6)
    val validBefore: Long = 0L,
    @ProtoNumber(7)
    val caFingerprint: String = "",
    @ProtoNumber(8)
    val criticalOptions: List<SshCertificateOptionProto> = emptyList(),
    @ProtoNumber(9)
    val extensions: List<SshCertificateOptionProto> = emptyList(),
    @ProtoNumber(10)
    val publicKeyMatches: Boolean = false,
)

@Serializable
internal class Ed25519KeyGenerateRequestProto

@Serializable
internal data class Ed25519KeyGenerateResultProto(
    @ProtoNumber(1)
    val privateKey: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class Ed25519SignRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val data: ByteArray,
)

@Serializable
internal data class Ed25519SignResultProto(
    @ProtoNumber(1)
    val signature: ByteArray = byteArrayOf(),
)

@Serializable
internal data class Ed25519VerifyRequestProto(
    @ProtoNumber(1)
    val publicKey: ByteArray,
    @ProtoNumber(2)
    val data: ByteArray,
    @ProtoNumber(3)
    val signature: ByteArray,
)

@Serializable
internal data class Ed25519VerifyResultProto(
    @ProtoNumber(1)
    val valid: Boolean = false,
)

@Serializable
internal enum class NoisePatternProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    XX_PSK3,

    @ProtoNumber(2)
    KK_HFS,

    @ProtoNumber(3)
    XX,

    @ProtoNumber(4)
    XX_HFS_PSK3,

    @ProtoNumber(5)
    XX_HFS,
}

/** An empty private key asks for a generated key pair. */
@Serializable
internal data class NoiseKeyPairRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseKeyPairResultProto(
    @ProtoNumber(1)
    val privateKey: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseHandshakeStreamOpenRequestProto(
    @ProtoNumber(1)
    val pattern: NoisePatternProto,
    @ProtoNumber(2)
    val initiator: Boolean,
    @ProtoNumber(3)
    val localPrivateKey: ByteArray,
    @ProtoNumber(4)
    val remotePublicKey: ByteArray = byteArrayOf(),
    @ProtoNumber(5)
    val psk: ByteArray = byteArrayOf(),
    @ProtoNumber(6)
    val prologue: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseHandshakeWriteRequestProto(
    @ProtoNumber(1)
    val handle: Long,
    @ProtoNumber(2)
    val payload: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseHandshakeReadRequestProto(
    @ProtoNumber(1)
    val handle: Long,
    @ProtoNumber(2)
    val message: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseHandshakeStatusRequestProto(
    @ProtoNumber(1)
    val handle: Long,
)

@Serializable
internal data class NoiseIntoTransportRequestProto(
    @ProtoNumber(1)
    val handle: Long,
)

@Serializable
internal data class NoiseTransportWriteRequestProto(
    @ProtoNumber(1)
    val handle: Long,
    @ProtoNumber(2)
    val payload: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseTransportReadRequestProto(
    @ProtoNumber(1)
    val handle: Long,
    @ProtoNumber(2)
    val message: ByteArray = byteArrayOf(),
)

@Serializable
internal data class NoiseHandshakeStatusResultProto(
    @ProtoNumber(1)
    val finished: Boolean = false,
    @ProtoNumber(2)
    val remoteStaticKey: ByteArray = byteArrayOf(),
    @ProtoNumber(3)
    val handshakeHash: ByteArray = byteArrayOf(),
)

@Serializable
internal data class X25519AgreeRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val publicKey: ByteArray,
)

@Serializable
internal data class X25519AgreeResultProto(
    @ProtoNumber(1)
    val sharedSecret: ByteArray = byteArrayOf(),
)

@Serializable
internal class MlKemKeyGenerateRequestProto

@Serializable
internal data class MlKemKeyGenerateResultProto(
    @ProtoNumber(1)
    val privateKey: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class MlKemEncapsulateRequestProto(
    @ProtoNumber(1)
    val publicKey: ByteArray,
)

@Serializable
internal data class MlKemEncapsulateResultProto(
    @ProtoNumber(1)
    val ciphertext: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val sharedSecret: ByteArray = byteArrayOf(),
)

@Serializable
internal data class MlKemDecapsulateRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val ciphertext: ByteArray,
)

@Serializable
internal data class MlKemDecapsulateResultProto(
    @ProtoNumber(1)
    val sharedSecret: ByteArray = byteArrayOf(),
)

@Serializable
internal data class XChaCha20Poly1305RequestProto(
    @ProtoNumber(1)
    val direction: CipherDirectionProto,
    @ProtoNumber(2)
    val key: ByteArray,
    @ProtoNumber(3)
    val nonce: ByteArray,
    @ProtoNumber(4)
    val associatedData: ByteArray,
    @ProtoNumber(5)
    val data: ByteArray,
)

@Serializable
internal enum class BitwardenContentFormatProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    UTF8,

    @ProtoNumber(2)
    PKCS8_PRIVATE_KEY,

    @ProtoNumber(3)
    SPKI_PUBLIC_KEY,

    @ProtoNumber(4)
    SYMMETRIC_KEY,

    @ProtoNumber(5)
    OCTET_STREAM,

    @ProtoNumber(6)
    CBOR,
}

@Serializable
internal data class BitwardenEncStringOpenRequestProto(
    @ProtoNumber(1)
    val key: ByteArray,
    @ProtoNumber(2)
    val coseEncrypt0: ByteArray,
)

@Serializable
internal data class BitwardenEncStringOpenResultProto(
    @ProtoNumber(1)
    val plaintext: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val contentFormat: BitwardenContentFormatProto = BitwardenContentFormatProto.UNSPECIFIED,
)

@Serializable
internal data class BitwardenEncStringSealRequestProto(
    @ProtoNumber(1)
    val key: ByteArray,
    @ProtoNumber(2)
    val plaintext: ByteArray,
    @ProtoNumber(3)
    val contentFormat: BitwardenContentFormatProto,
)

@Serializable
internal data class BitwardenEncStringSealResultProto(
    @ProtoNumber(1)
    val coseEncrypt0: ByteArray = byteArrayOf(),
)

@Serializable
internal enum class BitwardenDataEnvelopeNamespaceProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    VAULT_ITEM,
}

@Serializable
internal data class BitwardenDataEnvelopeOpenRequestProto(
    @ProtoNumber(1)
    val contentEncryptionKey: ByteArray,
    @ProtoNumber(2)
    val coseEncrypt0: ByteArray,
    @ProtoNumber(3)
    val expectedNamespace: BitwardenDataEnvelopeNamespaceProto,
)

@Serializable
internal data class BitwardenDataEnvelopeOpenResultProto(
    @ProtoNumber(1)
    val cbor: ByteArray = byteArrayOf(),
)

@Serializable
internal data class BitwardenDataEnvelopeSealRequestProto(
    @ProtoNumber(1)
    val cbor: ByteArray,
    @ProtoNumber(2)
    val namespace: BitwardenDataEnvelopeNamespaceProto,
)

@Serializable
internal data class BitwardenDataEnvelopeSealResultProto(
    @ProtoNumber(1)
    val coseEncrypt0: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val contentEncryptionKey: ByteArray = byteArrayOf(),
)

@Serializable
internal enum class BitwardenKeyAlgorithmProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    AES_256_CBC_HMAC_SHA256,

    @ProtoNumber(2)
    XAES_256_GCM,

    @ProtoNumber(3)
    XCHACHA20_POLY1305,

    @ProtoNumber(4)
    AES_256_GCM,
}

@Serializable
internal data class BitwardenKeyInspectRequestProto(
    @ProtoNumber(1)
    val key: ByteArray,
)

@Serializable
internal data class BitwardenKeyInspectResultProto(
    @ProtoNumber(1)
    val algorithm: BitwardenKeyAlgorithmProto = BitwardenKeyAlgorithmProto.UNSPECIFIED,
    @ProtoNumber(2)
    val canSealEncString: Boolean = false,
)

@Serializable
internal data class BitwardenAccountStateVerifyRequestProto(
    @ProtoNumber(1)
    val userKey: ByteArray,
    @ProtoNumber(2)
    val wrappedSigningKey: ByteArray,
    @ProtoNumber(3)
    val signedPublicKey: ByteArray,
    @ProtoNumber(4)
    val signedSecurityState: ByteArray,
)

@Serializable
internal data class BitwardenAccountStateVerifyResultProto(
    @ProtoNumber(1)
    val publicKeySpki: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val securityVersion: Long = 0,
)

@Serializable
internal data class Ed25519PublicKeyRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
)

@Serializable
internal data class Ed25519PublicKeyResultProto(
    @ProtoNumber(1)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class MlKemKeyFromSeedRequestProto(
    @ProtoNumber(1)
    val seed: ByteArray,
)

@Serializable
internal data class MlDsaPublicKeyFromSeedRequestProto(
    @ProtoNumber(1)
    val seed: ByteArray,
)

@Serializable
internal data class MlDsaPublicKeyFromSeedResultProto(
    @ProtoNumber(1)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class MlDsaSignRequestProto(
    @ProtoNumber(1)
    val seed: ByteArray,
    @ProtoNumber(2)
    val message: ByteArray,
)

@Serializable
internal data class MlDsaSignResultProto(
    @ProtoNumber(1)
    val signature: ByteArray = byteArrayOf(),
)

@Serializable
internal data class MlDsaVerifyRequestProto(
    @ProtoNumber(1)
    val publicKey: ByteArray,
    @ProtoNumber(2)
    val message: ByteArray,
    @ProtoNumber(3)
    val signature: ByteArray,
)

@Serializable
internal data class MlDsaVerifyResultProto(
    @ProtoNumber(1)
    val valid: Boolean = false,
)

@Serializable
internal enum class PublicKeyKindProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    ED25519,

    @ProtoNumber(2)
    X25519,

    @ProtoNumber(3)
    ML_KEM_1024,
}

@Serializable
internal data class PublicKeyCheckRequestProto(
    @ProtoNumber(1)
    val kind: PublicKeyKindProto,
    @ProtoNumber(2)
    val publicKey: ByteArray,
)

@Serializable
internal data class PublicKeyCheckResultProto(
    @ProtoNumber(1)
    val usable: Boolean = false,
)

@Serializable
internal data class X25519MlKemSealRequestProto(
    @ProtoNumber(1)
    val labelPrefix: ByteArray,
    @ProtoNumber(2)
    val label: ByteArray,
    @ProtoNumber(3)
    val context: ByteArray,
    @ProtoNumber(4)
    val publicKey: ByteArray,
    @ProtoNumber(5)
    val plaintext: ByteArray,
)

@Serializable
internal data class X25519MlKemOpenRequestProto(
    @ProtoNumber(1)
    val labelPrefix: ByteArray,
    @ProtoNumber(2)
    val label: ByteArray,
    @ProtoNumber(3)
    val context: ByteArray,
    @ProtoNumber(4)
    val x25519PrivateKey: ByteArray,
    @ProtoNumber(5)
    val mlKemPrivateKey: ByteArray,
    @ProtoNumber(6)
    val sealed: ByteArray,
)

@Serializable
internal data class PasswordWrapRequestProto(
    @ProtoNumber(1)
    val labelPrefix: ByteArray,
    @ProtoNumber(2)
    val password: ByteArray,
    @ProtoNumber(4)
    val hw: ByteArray,
    @ProtoNumber(5)
    val context: ByteArray,
    @ProtoNumber(6)
    val memoryKib: Int,
    @ProtoNumber(7)
    val iterations: Int,
    @ProtoNumber(8)
    val parallelism: Int,
    @ProtoNumber(9)
    val secret: ByteArray,
)

@Serializable
internal data class PasswordWrapResultProto(
    @ProtoNumber(1)
    val salt: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val wrapped: ByteArray = byteArrayOf(),
)

@Serializable
internal data class PasswordUnwrapRequestProto(
    @ProtoNumber(1)
    val labelPrefix: ByteArray,
    @ProtoNumber(2)
    val password: ByteArray,
    @ProtoNumber(3)
    val salt: ByteArray,
    @ProtoNumber(4)
    val hw: ByteArray,
    @ProtoNumber(5)
    val context: ByteArray,
    @ProtoNumber(6)
    val memoryKib: Int,
    @ProtoNumber(7)
    val iterations: Int,
    @ProtoNumber(8)
    val parallelism: Int,
    @ProtoNumber(9)
    val wrapped: ByteArray,
)

@Serializable
internal enum class PasskeyAlgorithmProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    ES256,

    @ProtoNumber(2)
    ES384,

    @ProtoNumber(3)
    ML_DSA_44,

    @ProtoNumber(4)
    ML_DSA_65,

    @ProtoNumber(5)
    EDDSA,

    @ProtoNumber(6)
    RS256,

    @ProtoNumber(7)
    ES512,

    @ProtoNumber(8)
    ML_DSA_87,
}

@Serializable
internal enum class PasskeyKeyProfileProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EC_P256,

    @ProtoNumber(2)
    EC_P384,

    @ProtoNumber(3)
    ML_DSA_44,

    @ProtoNumber(4)
    ML_DSA_65,

    @ProtoNumber(5)
    ED25519,

    @ProtoNumber(6)
    RSA,

    @ProtoNumber(7)
    EC_P521,

    @ProtoNumber(8)
    ML_DSA_87,
}

@Serializable
internal enum class PasskeyKeyErrorProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    MALFORMED,

    @ProtoNumber(2)
    UNSUPPORTED,

    @ProtoNumber(3)
    RESOURCE_LIMIT,
}

@Serializable
internal data class PasskeyKeyGenerateRequestProto(
    @ProtoNumber(1)
    val algorithm: PasskeyAlgorithmProto,
)

@Serializable
internal data class PasskeyKeyInspectRequestProto(
    @ProtoNumber(1)
    val privateKeyPkcs8: ByteArray,
)

@Serializable
internal data class PasskeySignRequestProto(
    @ProtoNumber(1)
    val algorithm: PasskeyAlgorithmProto,
    @ProtoNumber(2)
    val privateKeyPkcs8: ByteArray,
    @ProtoNumber(3)
    val data: ByteArray,
)

@Serializable
internal data class PasskeyKeyMaterialProto(
    @ProtoNumber(1)
    val profile: PasskeyKeyProfileProto = PasskeyKeyProfileProto.UNSPECIFIED,
    @ProtoNumber(2)
    val privateKeyPkcs8: ByteArray = byteArrayOf(),
    @ProtoNumber(3)
    val publicKeyX: ByteArray = byteArrayOf(),
    @ProtoNumber(4)
    val publicKeyY: ByteArray = byteArrayOf(),
    @ProtoNumber(5)
    val publicKeySpki: ByteArray = byteArrayOf(),
    @ProtoNumber(6)
    val publicKeyRaw: ByteArray = byteArrayOf(),
    @ProtoNumber(7)
    val publicKeyN: ByteArray = byteArrayOf(),
    @ProtoNumber(8)
    val publicKeyE: ByteArray = byteArrayOf(),
)

@Serializable
internal data class PasskeyKeyInspectionProto(
    @ProtoNumber(1)
    val keyMaterial: PasskeyKeyMaterialProto? = null,
    @ProtoNumber(2)
    val error: PasskeyKeyErrorProto = PasskeyKeyErrorProto.UNSPECIFIED,
)

@Serializable
internal data class PasskeySignatureProto(
    @ProtoNumber(1)
    val algorithm: PasskeyAlgorithmProto = PasskeyAlgorithmProto.UNSPECIFIED,
    @ProtoNumber(2)
    val signature: ByteArray = byteArrayOf(),
)

@Serializable
internal data class PasskeySignResultProto(
    @ProtoNumber(1)
    val signature: PasskeySignatureProto? = null,
    @ProtoNumber(2)
    val error: PasskeyKeyErrorProto = PasskeyKeyErrorProto.UNSPECIFIED,
)

@Serializable
internal data class SshKeyMaterialProto(
    @ProtoNumber(1)
    val type: SshKeyTypeProto = SshKeyTypeProto.UNSPECIFIED,
    @ProtoNumber(2)
    val privateKey: ByteArray = byteArrayOf(),
    @ProtoNumber(3)
    val publicKey: ByteArray = byteArrayOf(),
)

@Serializable
internal data class SshKeyDescriptionProto(
    @ProtoNumber(1)
    val privateKeyPem: String = "",
    @ProtoNumber(2)
    val publicKeyOpenSsh: String = "",
    @ProtoNumber(3)
    val privateFingerprint: String = "",
    @ProtoNumber(4)
    val publicFingerprint: String = "",
)

@Serializable
internal data class SshSignatureProto(
    @ProtoNumber(1)
    val algorithm: String = "",
    @ProtoNumber(2)
    val signature: ByteArray = byteArrayOf(),
)

@Serializable
internal enum class SshPrivateKeyImportErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    UNSUPPORTED_FORMAT,

    @ProtoNumber(2)
    UNSUPPORTED_ALGORITHM,

    @ProtoNumber(3)
    INVALID_PASSPHRASE,

    @ProtoNumber(4)
    MALFORMED_KEY,
}

@Serializable
internal data class SshPrivateKeyImportSuccessProto(
    @ProtoNumber(1)
    val keyMaterial: SshKeyMaterialProto? = null,
)

@Serializable
internal data class SshPrivateKeyImportNeedsPassphraseProto(
    @ProtoNumber(1)
    val formatLabel: String = "",
)

@Serializable
internal data class SshPrivateKeyImportErrorProto(
    @ProtoNumber(1)
    val reason: SshPrivateKeyImportErrorReasonProto = SshPrivateKeyImportErrorReasonProto.UNSPECIFIED,
)

@Serializable
internal data class SshPrivateKeyImportResultProto(
    @ProtoOneOf
    val result: SshPrivateKeyImportOutcomeProto? = null,
)

@Serializable
internal sealed interface SshPrivateKeyImportOutcomeProto

@Serializable
@SerialName("success")
internal data class SshPrivateKeyImportSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: SshPrivateKeyImportSuccessProto,
) : SshPrivateKeyImportOutcomeProto

@Serializable
@SerialName("needs_passphrase")
internal data class SshPrivateKeyImportNeedsPassphraseOutcomeProto(
    @ProtoNumber(2)
    val value: SshPrivateKeyImportNeedsPassphraseProto,
) : SshPrivateKeyImportOutcomeProto

@Serializable
@SerialName("error")
internal data class SshPrivateKeyImportErrorOutcomeProto(
    @ProtoNumber(3)
    val value: SshPrivateKeyImportErrorProto,
) : SshPrivateKeyImportOutcomeProto

@Serializable
internal data class OpenPgpPublicKeyParseRequestProto(
    @ProtoNumber(1)
    val keyData: ByteArray,
    @ProtoNumber(2)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpCertificationAuthorityProto(
    @ProtoNumber(1)
    val publicKey: ByteArray,
    @ProtoNumber(2)
    val primaryFingerprint: String,
)

@Serializable
internal data class OpenPgpUserIdCertificationEvaluateRequestProto(
    @ProtoNumber(1)
    val publicKey: ByteArray,
    @ProtoNumber(2)
    val authorities: List<OpenPgpCertificationAuthorityProto>,
    @ProtoNumber(3)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpUserIdCertificationEvaluateResultProto(
    @ProtoNumber(1)
    val confirmedUserIds: List<ByteArray> = emptyList(),
)

@Serializable
internal enum class OpenPgpVerifyKindProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    CLEAR_TEXT,

    @ProtoNumber(2)
    DETACHED,
}

@Serializable
internal data class OpenPgpVerifyRequestProto(
    @ProtoNumber(1)
    val kind: OpenPgpVerifyKindProto,
    @ProtoNumber(2)
    val content: ByteArray,
    @ProtoNumber(3)
    val signature: ByteArray = byteArrayOf(),
    @ProtoNumber(4)
    val publicKeys: List<ByteArray>,
    @ProtoNumber(5)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpDetachedVerifyStreamOpenRequestProto(
    @ProtoNumber(1)
    val signature: ByteArray,
    @ProtoNumber(2)
    val publicKeys: List<ByteArray>,
    @ProtoNumber(3)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpClearVerifyStreamOpenRequestProto(
    @ProtoNumber(1)
    val publicKeys: List<ByteArray>,
    @ProtoNumber(2)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpClearVerifyResultProto(
    @ProtoNumber(1)
    val verification: OpenPgpVerificationProto? = null,
    @ProtoNumber(2)
    val bodyValidUtf8: Boolean = false,
)

@Serializable
internal data class OpenPgpMetadataResolveRequestProto(
    @ProtoNumber(1)
    val privateKeyData: ByteArray? = null,
    @ProtoNumber(2)
    val publicKeyData: ByteArray? = null,
    @ProtoNumber(3)
    val normalizedFingerprint: String = "",
    @ProtoNumber(4)
    val candidateRevocationKeys: List<ByteArray>,
    @ProtoNumber(5)
    val referenceTimeEpochSeconds: Long? = null,
)

@Serializable
internal enum class OpenPgpPublicKeyParseErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EMPTY,

    @ProtoNumber(2)
    MALFORMED,

    @ProtoNumber(3)
    UNSUPPORTED_KEY_VERSION,

    @ProtoNumber(4)
    MULTIPLE_CERTIFICATES,
}

@Serializable
internal data class OpenPgpPublicSubKeyInfoProto(
    @ProtoNumber(1)
    val fingerprint: String = "",
    @ProtoNumber(2)
    val keygrip: String? = null,
    @ProtoNumber(3)
    val keyId: String = "",
    @ProtoNumber(4)
    val algorithm: String = "",
    @ProtoNumber(5)
    val bitStrength: Int? = null,
    @ProtoNumber(6)
    val canSign: Boolean = false,
    @ProtoNumber(7)
    val canEncrypt: Boolean = false,
    @ProtoNumber(8)
    val revoked: Boolean = false,
    @ProtoNumber(9)
    val createdAtEpochSeconds: Long? = null,
    @ProtoNumber(10)
    val expiresAtEpochSeconds: Long? = null,
    @ProtoNumber(11)
    val authenticated: Boolean = false,
    @ProtoNumber(12)
    val weakSelfSignatureAlgorithms: List<String> = emptyList(),
    @ProtoNumber(13)
    val canAuthenticate: Boolean = false,
    @ProtoNumber(14)
    val sshKeyType: SshKeyTypeProto = SshKeyTypeProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpUserIdInfoProto(
    @ProtoNumber(1)
    val identityId: String = "",
    @ProtoNumber(2)
    val userId: String = "",
    @ProtoNumber(3)
    val primary: Boolean = false,
    @ProtoNumber(4)
    val revoked: Boolean = false,
    @ProtoNumber(5)
    val canRevoke: Boolean = false,
    @ProtoNumber(6)
    val canReplace: Boolean = false,
    @ProtoNumber(7)
    val canMakePrimary: Boolean = false,
)

@Serializable
internal data class OpenPgpPublicKeyInfoProto(
    @ProtoNumber(1)
    val fingerprint: String = "",
    @ProtoNumber(2)
    val keygrip: String? = null,
    @ProtoNumber(3)
    val keyId: String = "",
    @ProtoNumber(4)
    val algorithm: String = "",
    @ProtoNumber(5)
    val bitStrength: Int? = null,
    @ProtoNumber(6)
    val userIds: List<String> = emptyList(),
    @ProtoNumber(7)
    val emails: List<String> = emptyList(),
    @ProtoNumber(8)
    val createdAtEpochSeconds: Long? = null,
    @ProtoNumber(9)
    val expiresAtEpochSeconds: Long? = null,
    @ProtoNumber(10)
    val revoked: Boolean = false,
    @ProtoNumber(11)
    val canSign: Boolean = false,
    @ProtoNumber(12)
    val canEncrypt: Boolean = false,
    @ProtoNumber(13)
    val publicKeyArmored: String = "",
    @ProtoNumber(14)
    val subkeys: List<OpenPgpPublicSubKeyInfoProto> = emptyList(),
    @ProtoNumber(15)
    val userIdDetails: List<OpenPgpUserIdInfoProto> = emptyList(),
    // Fields 16..17 are emitted by the native side and deliberately not read here.
    @ProtoNumber(18)
    val authenticated: Boolean = false,
    /**
     * `OpenPgpRenewalAuthorization` for the primary key. Held as a raw wire
     * value, like every other renewal field: a value this build does not know
     * must degrade to "no renewal", not fail the whole payload.
     */
    @ProtoNumber(19)
    val renewal: Int = 0,
    @ProtoNumber(20)
    val weakSelfSignatureAlgorithms: List<String> = emptyList(),
    @ProtoNumber(21)
    val userIdHistory: List<OpenPgpUserIdInfoProto> = emptyList(),
    @ProtoNumber(22)
    val canModifyUserIds: Boolean = false,
    @ProtoNumber(23)
    val primaryCanSign: Boolean = false,
    @ProtoNumber(24)
    val primaryCanEncrypt: Boolean = false,
    @ProtoNumber(25)
    val primaryCanAuthenticate: Boolean = false,
    @ProtoNumber(26)
    val primarySshKeyType: SshKeyTypeProto = SshKeyTypeProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpPublicKeyParseSuccessProto(
    @ProtoNumber(1)
    val keys: List<OpenPgpPublicKeyInfoProto> = emptyList(),
    @ProtoNumber(2)
    val skippedCertificates: Int = 0,
)

@Serializable
internal data class OpenPgpPublicKeyParseErrorProto(
    @ProtoNumber(1)
    val reason: OpenPgpPublicKeyParseErrorReasonProto =
        OpenPgpPublicKeyParseErrorReasonProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpPublicKeyParseResultProto(
    @ProtoOneOf
    val result: OpenPgpPublicKeyParseOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpPublicKeyParseOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpPublicKeyParseSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpPublicKeyParseSuccessProto,
) : OpenPgpPublicKeyParseOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpPublicKeyParseErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpPublicKeyParseErrorProto,
) : OpenPgpPublicKeyParseOutcomeProto

@Serializable
internal enum class OpenPgpVerificationStatusProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    VALID,

    @ProtoNumber(2)
    INVALID,

    @ProtoNumber(3)
    MISSING_PUBLIC_KEY,
}

internal enum class OpenPgpVerificationWarningProto(
    val wireValue: Int,
) {
    UNSPECIFIED(wireValue = 0),
    KEY_REVOKED(wireValue = 1),
    KEY_EXPIRED(wireValue = 2),
    SIGNATURE_EXPIRED(wireValue = 3),
    POLICY_CONFLICT(wireValue = 4),
    WEAK_DIGEST(wireValue = 5),
    ;

    companion object {
        fun fromWireValue(value: Int): OpenPgpVerificationWarningProto? =
            entries.firstOrNull { entry -> entry.wireValue == value }
    }
}

@Serializable
internal data class OpenPgpVerificationProto(
    @ProtoNumber(1)
    val status: OpenPgpVerificationStatusProto = OpenPgpVerificationStatusProto.UNSPECIFIED,
    @ProtoNumber(2)
    val keyId: String = "",
    @ProtoNumber(3)
    val fingerprint: String? = null,
    @ProtoNumber(4)
    val userIds: List<String> = emptyList(),
    @ProtoNumber(5)
    val createdAtEpochSeconds: Long? = null,
    @ProtoNumber(6)
    @ProtoPacked
    val warnings: List<Int> = emptyList(),
    @ProtoNumber(9)
    val signatures: List<OpenPgpVerificationProto> = emptyList(),
)

@Serializable
internal data class OpenPgpKeyComponentIndexV2Proto(
    @ProtoNumber(1)
    val fingerprint: String = "",
    @ProtoNumber(2)
    val role: Int = 0,
    @ProtoNumber(3)
    val publicKeyAlgorithmId: Int = 0,
    @ProtoNumber(4)
    val algorithm: String = "",
    @ProtoNumber(5)
    val keygrips: List<String> = emptyList(),
    @ProtoNumber(6)
    val storedSecretMaterial: Boolean = false,
    @ProtoNumber(7)
    @ProtoPacked
    val agentOperations: List<Int> = emptyList(),
    @ProtoNumber(8)
    val supportsMessageDecryption: Boolean = false,
)

@Serializable
internal data class OpenPgpLegacyDesignatedRevokerV2Proto(
    @ProtoNumber(1)
    val publicKeyAlgorithmId: Int = 0,
    @ProtoNumber(2)
    val fingerprint: String = "",
    @ProtoNumber(3)
    val keyClass: Int = 0,
    @ProtoNumber(4)
    val sensitive: Boolean = false,
)

@Serializable
internal data class OpenPgpCertificateIndexV2Proto(
    @ProtoNumber(1)
    val primaryFingerprint: String = "",
    @ProtoNumber(2)
    val components: List<OpenPgpKeyComponentIndexV2Proto> = emptyList(),
    @ProtoNumber(3)
    val legacyDesignatedRevokers: List<OpenPgpLegacyDesignatedRevokerV2Proto> = emptyList(),
)

@Serializable
internal data class OpenPgpComponentPolicyV2Proto(
    @ProtoNumber(1)
    val fingerprint: String = "",
    @ProtoNumber(2)
    @ProtoPacked
    val allowedNewDataUses: List<Int> = emptyList(),
    /**
     * `OpenPgpRenewalAuthorization`. Held as a raw wire value, like every other
     * enum in the V2 metadata block: a value this build does not know must
     * degrade to "no renewal", not fail the whole payload.
     */
    @ProtoNumber(3)
    val renewal: Int = 0,
    /** Unknown or absent `OpenPgpRevocationStatus` values remain indeterminate. */
    @ProtoNumber(4)
    val revocationStatus: Int = 0,
)

@Serializable
internal data class OpenPgpCertificateResolutionV2Proto(
    @ProtoNumber(1)
    val index: OpenPgpCertificateIndexV2Proto? = null,
    @ProtoNumber(2)
    val policy: List<OpenPgpComponentPolicyV2Proto> = emptyList(),
)

@Serializable
internal data class OpenPgpMetadataResolutionV2Proto(
    @ProtoNumber(1)
    val evaluatedAtEpochSeconds: Long = 0L,
    @ProtoNumber(2)
    val policyRevision: Int = 0,
    @ProtoNumber(3)
    val certificates: List<OpenPgpCertificateResolutionV2Proto> = emptyList(),
)

@Serializable
internal data class OpenPgpMetadataResolveResultProto(
    @ProtoNumber(2)
    val resolution: OpenPgpMetadataResolutionV2Proto? = null,
)

@Serializable
internal enum class OpenPgpKeyKindProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    LEGACY_ED25519_X25519,

    @ProtoNumber(2)
    RSA,

    @ProtoNumber(3)
    ED25519_X25519,

    @ProtoNumber(4)
    ML_DSA_65_ML_KEM_768,
}

@Serializable
internal enum class OpenPgpKeyVersionProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(4)
    V4,

    @ProtoNumber(6)
    V6,
}

@Serializable
internal data class OpenPgpKeyGenerateRequestProto(
    @ProtoNumber(1)
    val kind: OpenPgpKeyKindProto,
    @ProtoNumber(2)
    val userId: String,
    @ProtoNumber(3)
    val rsaBits: Int = 0,
    @ProtoNumber(4)
    val creationTimeEpochSeconds: Long,
    @ProtoNumber(5)
    @Serializable(with = ProtoUInt32Serializer::class)
    val expirationSeconds: UInt? = null,
    @ProtoNumber(6)
    val version: OpenPgpKeyVersionProto = OpenPgpKeyVersionProto.UNSPECIFIED,
)

internal object ProtoUInt32Serializer : KSerializer<UInt> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(
        serialName = "com.artemchep.keyguard.nativecrypto.ProtoUInt32",
        kind = PrimitiveKind.LONG,
    )

    override fun serialize(encoder: Encoder, value: UInt) {
        encoder.encodeLong(value.toLong())
    }

    override fun deserialize(decoder: Decoder): UInt {
        val value = decoder.decodeLong()
        if (value !in 0L..UInt.MAX_VALUE.toLong()) {
            throw SerializationException("uint32 value is out of range")
        }
        return value.toUInt()
    }
}

@Serializable
internal data class OpenPgpKeyMaterialProto(
    @ProtoNumber(1)
    val privateKeyArmored: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val publicKeyArmored: ByteArray = byteArrayOf(),
    @ProtoNumber(3)
    val fingerprint: String = "",
)

@Serializable
internal data class OpenPgpKeyImportRequestProto(
    @ProtoNumber(1)
    val keyData: ByteArray,
    @ProtoNumber(3)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(4)
    val passphrasesUtf8: List<ByteArray> = emptyList(),
)

@Serializable
internal enum class OpenPgpKeyImportErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EMPTY,

    @ProtoNumber(2)
    UNSUPPORTED_FORMAT,

    @ProtoNumber(3)
    INVALID_PASSPHRASE,

    @ProtoNumber(4)
    MALFORMED_KEY,
}

@Serializable
internal data class OpenPgpKeyImportSuccessProto(
    @ProtoNumber(1)
    val keyMaterial: OpenPgpKeyMaterialProto? = null,
)

@Serializable
internal data class OpenPgpKeyImportNeedsPassphraseProto(
    @ProtoNumber(1)
    val formatLabel: String = "",
    @ProtoNumber(2)
    val lockedFingerprints: List<String> = emptyList(),
    @ProtoNumber(3)
    @ProtoPacked
    val unlockingPassphraseIndexes: List<Int> = emptyList(),
)

@Serializable
internal data class OpenPgpKeyImportErrorProto(
    @ProtoNumber(1)
    val reason: OpenPgpKeyImportErrorReasonProto = OpenPgpKeyImportErrorReasonProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpKeyImportResultProto(
    @ProtoOneOf
    val result: OpenPgpKeyImportOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpKeyImportOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpKeyImportSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpKeyImportSuccessProto,
) : OpenPgpKeyImportOutcomeProto

@Serializable
@SerialName("needs_passphrase")
internal data class OpenPgpKeyImportNeedsPassphraseOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpKeyImportNeedsPassphraseProto,
) : OpenPgpKeyImportOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpKeyImportErrorOutcomeProto(
    @ProtoNumber(3)
    val value: OpenPgpKeyImportErrorProto,
) : OpenPgpKeyImportOutcomeProto

@Serializable
internal enum class OpenPgpSignKindProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    CLEAR_TEXT,

    @ProtoNumber(2)
    DETACHED,
}

@Serializable
internal data class OpenPgpSignRequestProto(
    @ProtoNumber(1)
    val kind: OpenPgpSignKindProto,
    @ProtoNumber(2)
    val content: ByteArray,
    @ProtoNumber(3)
    val privateKey: ByteArray,
    @ProtoNumber(4)
    val preferredFingerprint: String = "",
    @ProtoNumber(5)
    val armored: Boolean,
    @ProtoNumber(6)
    val signatureTimeEpochSeconds: Long? = null,
    @ProtoNumber(7)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(8)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal data class OpenPgpDetachedSignStreamOpenRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val preferredFingerprint: String = "",
    @ProtoNumber(3)
    val armored: Boolean,
    @ProtoNumber(4)
    val signatureTimeEpochSeconds: Long? = null,
    @ProtoNumber(5)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(6)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal data class OpenPgpDetachedSignFinalProto(
    @ProtoNumber(1)
    val signature: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val hashAlgorithmId: Int = 0,
)

@Serializable
internal data class OpenPgpClearSignStreamOpenRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val preferredFingerprint: String = "",
    @ProtoNumber(3)
    val signatureTimeEpochSeconds: Long? = null,
    @ProtoNumber(4)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(5)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal data class OpenPgpEncryptRequestProto(
    @ProtoNumber(1)
    val content: ByteArray,
    @ProtoNumber(2)
    val publicKeys: List<ByteArray>,
    @ProtoNumber(3)
    val signingPrivateKey: ByteArray? = null,
    @ProtoNumber(4)
    val preferredSigningFingerprint: String = "",
    @ProtoNumber(5)
    val fileName: String,
    @ProtoNumber(6)
    val armored: Boolean,
    @ProtoNumber(7)
    val literalTimeEpochSeconds: Long? = null,
    @ProtoNumber(8)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(9)
    val enableCompression: Boolean? = null,
    @ProtoNumber(10)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal data class OpenPgpEncryptStreamOpenRequestProto(
    @ProtoNumber(1)
    val publicKeys: List<ByteArray>,
    @ProtoNumber(2)
    val signingPrivateKey: ByteArray? = null,
    @ProtoNumber(3)
    val preferredSigningFingerprint: String = "",
    @ProtoNumber(4)
    val fileName: String,
    @ProtoNumber(5)
    val armored: Boolean,
    @ProtoNumber(6)
    val literalTimeEpochSeconds: Long? = null,
    @ProtoNumber(7)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(8)
    val enableCompression: Boolean? = null,
    @ProtoNumber(9)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal enum class OpenPgpProtectionModeProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    SEIPD_V1_MDC,

    @ProtoNumber(2)
    GNUPG_OCB,

    @ProtoNumber(3)
    SEIPD_V2_AEAD,
}

@Serializable
internal data class OpenPgpEncryptResultProto(
    @ProtoNumber(1)
    val data: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val protectionMode: OpenPgpProtectionModeProto = OpenPgpProtectionModeProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpEncryptFinalProto(
    @ProtoNumber(1)
    val data: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val protectionMode: OpenPgpProtectionModeProto = OpenPgpProtectionModeProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpDecryptRequestProto(
    @ProtoNumber(1)
    val content: ByteArray,
    @ProtoNumber(2)
    val privateKeys: List<ByteArray>,
    @ProtoNumber(3)
    val verificationPublicKeys: List<ByteArray>,
    @ProtoNumber(4)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(5)
    val allowSignedOnly: Boolean? = null,
)

@Serializable
internal data class OpenPgpDecryptStreamOpenRequestProto(
    @ProtoNumber(1)
    val privateKeys: List<ByteArray>,
    @ProtoNumber(2)
    val verificationPublicKeys: List<ByteArray>,
    @ProtoNumber(3)
    val referenceTimeEpochSeconds: Long? = null,
    @ProtoNumber(4)
    val allowSignedOnly: Boolean? = null,
    @ProtoNumber(5)
    val stagingDirectory: String? = null,
)

@Serializable
internal data class OpenPgpLiteralMetadataProto(
    @ProtoNumber(1)
    val fileName: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val format: Int = 0,
    @ProtoNumber(3)
    val modificationTimeEpochSeconds: Long = 0L,
    @ProtoNumber(4)
    val originalSize: Long = 0L,
)

internal enum class OpenPgpDecryptionWarningProto(
    val wireValue: Int,
) {
    UNSPECIFIED(wireValue = 0),
    WEAK_RSA_KEY(wireValue = 1),
    ELGAMAL_KEY(wireValue = 2),
    ;

    companion object {
        fun fromWireValue(value: Int): OpenPgpDecryptionWarningProto? =
            entries.firstOrNull { entry -> entry.wireValue == value }
    }
}

@Serializable
internal data class OpenPgpDecryptFinalProto(
    @ProtoNumber(1)
    val data: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val verification: OpenPgpVerificationProto? = null,
    @ProtoNumber(3)
    val metadata: OpenPgpLiteralMetadataProto? = null,
    @ProtoNumber(4)
    val encrypted: Boolean = false,
    @ProtoNumber(5)
    val declaredCharset: String? = null,
    @ProtoNumber(6)
    val decryptionKeyFingerprint: String? = null,
    @ProtoNumber(7)
    @ProtoPacked
    val warnings: List<Int> = emptyList(),
)

@Serializable
internal data class OpenPgpExpirationUpdateRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val publicKey: ByteArray,
    @ProtoNumber(3)
    val expectedPrimaryFingerprint: String,
    @ProtoNumber(4)
    val componentFingerprints: List<String>,
    @ProtoNumber(5)
    val expiresAtEpochSeconds: Long? = null,
    @ProtoNumber(6)
    val candidateRevocationKeys: List<ByteArray>,
    @ProtoNumber(7)
    val referenceTimeEpochSeconds: Long,
)

@Serializable
internal enum class OpenPgpExpirationUpdateErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EMPTY_PRIVATE_KEY,

    @ProtoNumber(2)
    MALFORMED_KEY,

    @ProtoNumber(3)
    FINGERPRINT_MISMATCH,

    @ProtoNumber(4)
    NO_COMPONENTS_SELECTED,

    @ProtoNumber(5)
    COMPONENT_NOT_FOUND,

    @ProtoNumber(6)
    REVOKED_COMPONENT,

    @ProtoNumber(7)
    UNRESOLVED_REVOCATION_AUTHORITY,

    @ProtoNumber(8)
    UNSUPPORTED_KEY_VERSION,

    @ProtoNumber(9)
    MISSING_SECRET_KEY,

    @ProtoNumber(10)
    PROTECTED_SECRET_KEY,

    @ProtoNumber(11)
    MISSING_SELF_SIGNATURE,

    @ProtoNumber(12)
    INVALID_EXPIRATION,

    @ProtoNumber(13)
    TIME_CONFLICT,

    @ProtoNumber(14)
    SIGNATURE_VERIFICATION_FAILED,

    @ProtoNumber(15)
    METADATA_RESOLUTION_FAILED,

    @ProtoNumber(16)
    INTERNAL_FAILURE,

    @ProtoNumber(17)
    UNSUPPORTED_SIGNING_HASH,
}

@Serializable
internal data class OpenPgpExpirationUpdateSuccessProto(
    @ProtoNumber(1)
    val keyMaterial: OpenPgpKeyMaterialProto? = null,
    @ProtoNumber(3)
    val certificateIndex: OpenPgpCertificateIndexV2Proto? = null,
)

@Serializable
internal data class OpenPgpExpirationUpdateErrorProto(
    @ProtoNumber(1)
    val reason: OpenPgpExpirationUpdateErrorReasonProto =
        OpenPgpExpirationUpdateErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(2)
    val retryAtEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpExpirationUpdateResultProto(
    @ProtoOneOf
    val result: OpenPgpExpirationUpdateOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpExpirationUpdateOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpExpirationUpdateSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpExpirationUpdateSuccessProto,
) : OpenPgpExpirationUpdateOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpExpirationUpdateErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpExpirationUpdateErrorProto,
) : OpenPgpExpirationUpdateOutcomeProto

@Serializable
internal enum class OpenPgpCertificateMaterialInputErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EMPTY_CERTIFICATE,

    @ProtoNumber(2)
    MALFORMED_CERTIFICATE,

    @ProtoNumber(3)
    UNSUPPORTED_KEY_VERSION,

    @ProtoNumber(4)
    FINGERPRINT_MISMATCH,

    @ProtoNumber(5)
    COMPONENT_COLLISION,

    @ProtoNumber(6)
    RESOURCE_LIMIT,

    @ProtoNumber(7)
    UNSUPPORTED_TSK_LAYOUT,
}

@Serializable
internal enum class OpenPgpCertificateMaterialPairErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    MISSING_MATERIAL,

    @ProtoNumber(3)
    FINGERPRINT_MISMATCH,

    @ProtoNumber(4)
    COMPONENT_COLLISION,

    @ProtoNumber(5)
    RESOURCE_LIMIT,

    @ProtoNumber(6)
    INVALID_REBUILT_OUTPUT,

    @ProtoNumber(7)
    CONFLICTING_SECRET_MATERIAL,
}

@Serializable
internal data class OpenPgpCertificateMaterialReconcileErrorProto(
    @ProtoNumber(1)
    val existingPublicInputError: OpenPgpCertificateMaterialInputErrorReasonProto =
        OpenPgpCertificateMaterialInputErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(2)
    val incomingPublicInputError: OpenPgpCertificateMaterialInputErrorReasonProto =
        OpenPgpCertificateMaterialInputErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(3)
    val existingSecretInputError: OpenPgpCertificateMaterialInputErrorReasonProto =
        OpenPgpCertificateMaterialInputErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(4)
    val incomingSecretInputError: OpenPgpCertificateMaterialInputErrorReasonProto =
        OpenPgpCertificateMaterialInputErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(5)
    val pairError: OpenPgpCertificateMaterialPairErrorReasonProto =
        OpenPgpCertificateMaterialPairErrorReasonProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpCertificateMaterialReconcileV2RequestProto(
    @ProtoNumber(1)
    val expectedPrimaryFingerprint: String,
    @ProtoNumber(2)
    val existingPublicCertificate: ByteArray? = null,
    @ProtoNumber(3)
    val incomingPublicCertificate: ByteArray? = null,
    @ProtoNumber(4)
    val existingSecretCertificate: ByteArray? = null,
    @ProtoNumber(5)
    val incomingSecretCertificate: ByteArray? = null,
)

@Serializable
internal data class OpenPgpCertificateMaterialInputContributionProto(
    @ProtoNumber(1)
    val present: Boolean = false,
    @ProtoNumber(2)
    val uniquePublicEvidence: Boolean = false,
    @ProtoNumber(3)
    val uniqueSecretCapability: Boolean = false,
)

@Serializable
internal data class OpenPgpCertificateMaterialContributionsProto(
    @ProtoNumber(1)
    val existingPublic: OpenPgpCertificateMaterialInputContributionProto? = null,
    @ProtoNumber(2)
    val incomingPublic: OpenPgpCertificateMaterialInputContributionProto? = null,
    @ProtoNumber(3)
    val existingSecret: OpenPgpCertificateMaterialInputContributionProto? = null,
    @ProtoNumber(4)
    val incomingSecret: OpenPgpCertificateMaterialInputContributionProto? = null,
)

@Serializable
internal data class OpenPgpCertificateMaterialReconcileV2SuccessProto(
    @ProtoNumber(1)
    val localPublicMaterial: ByteArray = byteArrayOf(),
    @ProtoNumber(2)
    val localSecretMaterial: ByteArray? = null,
    @ProtoNumber(3)
    val transferablePublicCertificate: ByteArray? = null,
    @ProtoNumber(4)
    val transferableSecretKey: ByteArray? = null,
    @ProtoNumber(5)
    val primaryFingerprint: String = "",
    @ProtoNumber(6)
    val contributions: OpenPgpCertificateMaterialContributionsProto? = null,
    /** Numbers: kotlinx.serialization can't read the packed enum list that Rust sends. */
    @ProtoNumber(7)
    @ProtoPacked
    val withheldReasons: List<Int> = emptyList(),
)

@Serializable
internal data class OpenPgpCertificateMaterialReconcileV2ResultProto(
    @ProtoOneOf
    val result: OpenPgpCertificateMaterialReconcileV2OutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpCertificateMaterialReconcileV2OutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpCertificateMaterialReconcileV2SuccessProto,
) : OpenPgpCertificateMaterialReconcileV2OutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpCertificateMaterialReconcileV2ErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpCertificateMaterialReconcileErrorProto,
) : OpenPgpCertificateMaterialReconcileV2OutcomeProto

@Serializable
internal data class OpenPgpUserIdRevocationRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val publicKey: ByteArray,
    @ProtoNumber(3)
    val expectedPrimaryFingerprint: String,
    @ProtoNumber(4)
    val identityId: String,
    @ProtoNumber(5)
    val candidateRevocationKeys: List<ByteArray> = emptyList(),
    @ProtoNumber(6)
    val referenceTimeEpochSeconds: Long,
)

@Serializable
internal data class OpenPgpUserIdRevocationSuccessProto(
    @ProtoNumber(1)
    val keyMaterial: OpenPgpKeyMaterialProto? = null,
    /** Empty for an unchanged result or a local-only mutation. */
    @ProtoNumber(3)
    val revocationCertificateArmored: ByteArray = byteArrayOf(),
    @ProtoNumber(4)
    val changed: Boolean = false,
    @ProtoNumber(5)
    val effectiveAtEpochSeconds: Long = 0L,
    @ProtoNumber(6)
    val certificateIndex: OpenPgpCertificateIndexV2Proto? = null,
)

@Serializable
internal data class OpenPgpUserIdRevocationResultProto(
    @ProtoOneOf
    val result: OpenPgpUserIdRevocationOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpUserIdRevocationOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpUserIdRevocationSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpUserIdRevocationSuccessProto,
) : OpenPgpUserIdRevocationOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpUserIdRevocationErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpUserIdMutationErrorProto,
) : OpenPgpUserIdRevocationOutcomeProto

@Serializable
internal data class OpenPgpUserIdReplacementRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val publicKey: ByteArray,
    @ProtoNumber(3)
    val expectedPrimaryFingerprint: String,
    @ProtoNumber(4)
    val oldIdentityId: String,
    @ProtoNumber(5)
    val newUserId: String,
    @ProtoNumber(6)
    val candidateRevocationKeys: List<ByteArray> = emptyList(),
    @ProtoNumber(7)
    val referenceTimeEpochSeconds: Long,
)

@Serializable
internal enum class OpenPgpUserIdMutationErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    EMPTY_PRIVATE_KEY,

    @ProtoNumber(2)
    MALFORMED_KEY,

    @ProtoNumber(3)
    FINGERPRINT_MISMATCH,

    @ProtoNumber(4)
    TARGET_NOT_FOUND,

    @ProtoNumber(5)
    TARGET_INACTIVE,

    @ProtoNumber(6)
    INVALID_NEW_USER_ID,

    @ProtoNumber(7)
    SAME_IDENTITY,

    @ProtoNumber(8)
    DUPLICATE_IDENTITY,

    @ProtoNumber(9)
    PREVIOUSLY_REVOKED_IDENTITY,

    @ProtoNumber(10)
    AMBIGUOUS_PRIMARY,

    @ProtoNumber(11)
    UNSUPPORTED_KEY_VERSION,

    @ProtoNumber(12)
    PROTECTED_SECRET_KEY,

    @ProtoNumber(13)
    MISSING_SELF_SIGNATURE,

    @ProtoNumber(14)
    NON_REVOCABLE,

    @ProtoNumber(15)
    UNSUPPORTED_TEMPLATE,

    @ProtoNumber(16)
    TIME_CONFLICT,

    @ProtoNumber(17)
    SIGNATURE_VERIFICATION_FAILED,

    @ProtoNumber(18)
    METADATA_RESOLUTION_FAILED,

    @ProtoNumber(19)
    INTERNAL_FAILURE,

    @ProtoNumber(20)
    CERTIFICATE_REVOKED,

    @ProtoNumber(21)
    UNRESOLVED_REVOCATION_AUTHORITY,

    @ProtoNumber(22)
    UNSUPPORTED_SIGNING_HASH,

    @ProtoNumber(23)
    POLICY_CONFLICT,

    @ProtoNumber(24)
    LAST_USER_ID,
}

@Serializable
internal data class OpenPgpUserIdReplacementSuccessProto(
    @ProtoNumber(1)
    val keyMaterial: OpenPgpKeyMaterialProto? = null,
    /** Empty for an unchanged result or a local-only mutation. */
    @ProtoNumber(3)
    val replacementCertificateArmored: ByteArray = byteArrayOf(),
    @ProtoNumber(4)
    val changed: Boolean = false,
    @ProtoNumber(5)
    val effectiveAtEpochSeconds: Long = 0L,
    @ProtoNumber(6)
    val oldIdentityId: String = "",
    @ProtoNumber(7)
    val newIdentityId: String = "",
    @ProtoNumber(8)
    val primaryUserId: String = "",
    @ProtoNumber(9)
    val certificateIndex: OpenPgpCertificateIndexV2Proto? = null,
)

@Serializable
internal data class OpenPgpUserIdMutationErrorProto(
    @ProtoNumber(1)
    val reason: OpenPgpUserIdMutationErrorReasonProto =
        OpenPgpUserIdMutationErrorReasonProto.UNSPECIFIED,
    @ProtoNumber(2)
    val retryAtEpochSeconds: Long? = null,
)

@Serializable
internal data class OpenPgpUserIdReplacementResultProto(
    @ProtoOneOf
    val result: OpenPgpUserIdReplacementOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpUserIdReplacementOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpUserIdReplacementSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpUserIdReplacementSuccessProto,
) : OpenPgpUserIdReplacementOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpUserIdReplacementErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpUserIdMutationErrorProto,
) : OpenPgpUserIdReplacementOutcomeProto

@Serializable
internal enum class OpenPgpAgentErrorReasonProto {
    @ProtoNumber(0)
    UNSPECIFIED,

    @ProtoNumber(1)
    KEY_NOT_FOUND,

    @ProtoNumber(2)
    UNSUPPORTED_ALGORITHM,
}

@Serializable
internal data class OpenPgpAgentSignRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val preferredFingerprint: String,
    @ProtoNumber(3)
    val hashAlgorithm: String,
    @ProtoNumber(4)
    val hash: ByteArray,
    @ProtoNumber(5)
    val candidateRevocationKeys: List<ByteArray>,
)

@Serializable
internal data class OpenPgpAgentSignSuccessProto(
    @ProtoNumber(1)
    val canonicalSexp: ByteArray = byteArrayOf(),
)

@Serializable
internal data class OpenPgpAgentErrorProto(
    @ProtoNumber(1)
    val reason: OpenPgpAgentErrorReasonProto = OpenPgpAgentErrorReasonProto.UNSPECIFIED,
)

@Serializable
internal data class OpenPgpAgentSignResultProto(
    @ProtoOneOf
    val result: OpenPgpAgentSignOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpAgentSignOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpAgentSignSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpAgentSignSuccessProto,
) : OpenPgpAgentSignOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpAgentSignErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpAgentErrorProto,
) : OpenPgpAgentSignOutcomeProto

@Serializable
internal data class OpenPgpAgentDecryptRequestProto(
    @ProtoNumber(1)
    val privateKey: ByteArray,
    @ProtoNumber(2)
    val preferredFingerprint: String,
    @ProtoNumber(3)
    val ciphertext: ByteArray,
    @ProtoNumber(4)
    val unwrapEcdh: Boolean,
)

@Serializable
internal data class OpenPgpAgentDecryptSuccessProto(
    @ProtoNumber(1)
    val canonicalSexp: ByteArray = byteArrayOf(),
)

@Serializable
internal data class OpenPgpAgentDecryptResultProto(
    @ProtoOneOf
    val result: OpenPgpAgentDecryptOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpAgentDecryptOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpAgentDecryptSuccessOutcomeProto(
    @ProtoNumber(1)
    val value: OpenPgpAgentDecryptSuccessProto,
) : OpenPgpAgentDecryptOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpAgentDecryptErrorOutcomeProto(
    @ProtoNumber(2)
    val value: OpenPgpAgentErrorProto,
) : OpenPgpAgentDecryptOutcomeProto

@Serializable
internal data class NativeResponseProto(
    @ProtoNumber(1)
    val protocolVersion: Int = 0,
    @ProtoNumber(2)
    val status: NativeStatusProto? = null,
    @ProtoOneOf
    val result: NativeResponseResultProto? = null,
)

@Serializable
internal sealed interface NativeResponseResultProto

@Serializable
@SerialName("bytes_value")
internal data class BytesResultProto(
    @ProtoNumber(10)
    val value: ByteArray,
) : NativeResponseResultProto

@Serializable
@SerialName("int32_value")
internal data class Int32ResultProto(
    @ProtoNumber(11)
    @ProtoType(ProtoIntegerType.SIGNED)
    val value: Int,
) : NativeResponseResultProto

@Serializable
@SerialName("uint64_value")
internal data class UInt64ResultProto(
    @ProtoNumber(12)
    val value: Long,
) : NativeResponseResultProto

@Serializable
internal enum class NativeErrorCodeProto {
    @ProtoNumber(0)
    OK,

    @ProtoNumber(1)
    INVALID_REQUEST,

    @ProtoNumber(2)
    UNSUPPORTED_PROTOCOL,

    @ProtoNumber(3)
    INVALID_ARGUMENT,

    @ProtoNumber(4)
    RESOURCE_LIMIT,

    @ProtoNumber(5)
    CRYPTO_FAILURE,

    @ProtoNumber(6)
    AUTHENTICATION_FAILED,

    @ProtoNumber(7)
    INVALID_SESSION,

    @ProtoNumber(8)
    PANIC,

    @ProtoNumber(9)
    INTERNAL,

    @ProtoNumber(10)
    UNSUPPORTED_KEY_VERSION,

    @ProtoNumber(11)
    NO_USABLE_KEY,

    @ProtoNumber(12)
    UNSUPPORTED_OPERATION,
}

/** Maps a non-OK wire status to its public error code; OK never reaches callers as a failure. */
internal fun NativeErrorCodeProto.toErrorCode(): NativeCryptoErrorCode = when (this) {
    NativeErrorCodeProto.OK,
    NativeErrorCodeProto.INTERNAL,
    -> NativeCryptoErrorCode.INTERNAL

    NativeErrorCodeProto.INVALID_REQUEST -> NativeCryptoErrorCode.INVALID_REQUEST
    NativeErrorCodeProto.UNSUPPORTED_PROTOCOL -> NativeCryptoErrorCode.UNSUPPORTED_PROTOCOL
    NativeErrorCodeProto.INVALID_ARGUMENT -> NativeCryptoErrorCode.INVALID_ARGUMENT
    NativeErrorCodeProto.RESOURCE_LIMIT -> NativeCryptoErrorCode.RESOURCE_LIMIT
    NativeErrorCodeProto.CRYPTO_FAILURE -> NativeCryptoErrorCode.CRYPTO_FAILURE
    NativeErrorCodeProto.AUTHENTICATION_FAILED -> NativeCryptoErrorCode.AUTHENTICATION_FAILED
    NativeErrorCodeProto.INVALID_SESSION -> NativeCryptoErrorCode.INVALID_SESSION
    NativeErrorCodeProto.PANIC -> NativeCryptoErrorCode.PANIC
    NativeErrorCodeProto.UNSUPPORTED_KEY_VERSION -> NativeCryptoErrorCode.UNSUPPORTED_KEY_VERSION
    NativeErrorCodeProto.NO_USABLE_KEY -> NativeCryptoErrorCode.NO_USABLE_KEY
    NativeErrorCodeProto.UNSUPPORTED_OPERATION -> NativeCryptoErrorCode.UNSUPPORTED_OPERATION
}

@Serializable
internal data class NativeStatusProto(
    @ProtoNumber(1)
    val code: NativeErrorCodeProto = NativeErrorCodeProto.OK,
    @ProtoNumber(2)
    val operation: String = "",
)

/**
 * Decodes a domain payload returned inside `bytes_value`, then wipes [payload].
 * A payload that does not decode is a malformed response.
 */
internal inline fun <reified T> decodeNativeCryptoPayload(
    operation: String,
    payload: ByteArray,
): T = try {
    ProtoBuf.decodeFromByteArray<T>(payload)
} catch (_: IllegalArgumentException) {
    // Also covers SerializationException, which extends IllegalArgumentException.
    throw NativeCryptoException(
        operation = operation,
        code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
    )
} finally {
    payload.fill(0)
}

internal fun NativeResponseResultProto.requireBytes(operation: String): ByteArray =
    (this as? BytesResultProto)?.value
        ?: throw NativeCryptoException(
            operation = operation,
            code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
        )


@Serializable
@SerialName("open_pgp_user_id_update")
internal data class OpenPgpUserIdUpdateOperationProto(
    @ProtoNumber(60) val value: OpenPgpUserIdUpdateRequestProto,
) : NativeRequestOperationProto

@Serializable
internal data class OpenPgpUserIdUpdateRequestProto(
    @ProtoNumber(1) val privateKey: ByteArray,
    @ProtoNumber(2) val publicKey: ByteArray,
    @ProtoNumber(3) val expectedPrimaryFingerprint: String,
    @ProtoNumber(4) val candidateRevocationKeys: List<ByteArray>,
    @ProtoNumber(5) val referenceTimeEpochSeconds: Long,
    @ProtoOneOf val change: OpenPgpUserIdChangeProto,
)

@Serializable
internal sealed interface OpenPgpUserIdChangeProto

@Serializable
@SerialName("new_user_id")
internal data class OpenPgpUserIdAddChangeProto(
    @ProtoNumber(6) val value: String,
) : OpenPgpUserIdChangeProto

@Serializable
@SerialName("primary_identity_id")
internal data class OpenPgpUserIdPrimaryChangeProto(
    @ProtoNumber(7) val value: String,
) : OpenPgpUserIdChangeProto

@Serializable
internal data class OpenPgpUserIdUpdateSuccessProto(
    @ProtoNumber(1) val keyMaterial: OpenPgpKeyMaterialProto? = null,
    @ProtoNumber(2) val certificateIndex: OpenPgpCertificateIndexV2Proto? = null,
    @ProtoNumber(3) val changed: Boolean = false,
)

@Serializable
internal data class OpenPgpUserIdUpdateResultProto(
    @ProtoOneOf val result: OpenPgpUserIdUpdateOutcomeProto? = null,
)

@Serializable
internal sealed interface OpenPgpUserIdUpdateOutcomeProto

@Serializable
@SerialName("success")
internal data class OpenPgpUserIdUpdateSuccessOutcomeProto(
    @ProtoNumber(1) val value: OpenPgpUserIdUpdateSuccessProto,
) : OpenPgpUserIdUpdateOutcomeProto

@Serializable
@SerialName("error")
internal data class OpenPgpUserIdUpdateErrorOutcomeProto(
    @ProtoNumber(2) val value: OpenPgpUserIdMutationErrorProto,
) : OpenPgpUserIdUpdateOutcomeProto

@Serializable
@SerialName("pkcs12")
internal data class Pkcs12OperationProto(
    @ProtoNumber(62) val value: Pkcs12RequestProto,
) : NativeRequestOperationProto

@Serializable
internal data class Pkcs12RequestProto(
    @ProtoNumber(1) val data: ByteArray,
    @ProtoNumber(2) val passwordUtf8: ByteArray? = null,
    @ProtoNumber(3) val normalize: Boolean = false,
    @ProtoNumber(4) val outputPasswordUtf8: ByteArray? = null,
    @ProtoNumber(5) val exportPrivateKey: Boolean = false,
)

@Serializable
internal data class Pkcs12ResultProto(
    @ProtoNumber(6) val privateKeyDer: ByteArray = byteArrayOf(),
    @ProtoNumber(1) val status: Int = 0,
    @ProtoNumber(2) val normalizedPkcs12: ByteArray = byteArrayOf(),
    @ProtoNumber(3) val displayName: String = "",
    @ProtoNumber(4) val issuer: String = "",
    @ProtoNumber(5) val expiresAt: Long = 0L,
    @ProtoNumber(7) val subject: String = "",
    @ProtoNumber(8) val issuerCommonName: String = "",
    @ProtoNumber(9) val notBefore: Long = 0L,
    @ProtoNumber(10) val serialNumber: ByteArray = byteArrayOf(),
    @ProtoNumber(11) val sha256Fingerprint: ByteArray = byteArrayOf(),
    @ProtoNumber(12) val keyType: String = "",
)

@Serializable
@SerialName("pem_inspect")
internal data class PemInspectOperationProto(
    @ProtoNumber(82) val value: PemInspectRequestProto,
) : NativeRequestOperationProto

@Serializable
internal data class PemInspectRequestProto(
    @ProtoNumber(1) val data: ByteArray,
    @ProtoNumber(2) val maxBlocks: Int = 0,
)

@Serializable
internal data class PemInspectResultProto(
    @ProtoNumber(1) val blocks: List<PemBlockProto> = emptyList(),
    @ProtoNumber(2) val skippedBlocks: Int = 0,
)

@Serializable
internal data class PemBlockProto(
    @ProtoNumber(1) val label: String = "",
    @ProtoNumber(2) val byteLength: Int = 0,
    @ProtoNumber(10) val certificate: PemCertificateProto? = null,
    @ProtoNumber(11) val publicKey: PemPublicKeyProto? = null,
    @ProtoNumber(12) val privateKey: PemPrivateKeyProto? = null,
    @ProtoNumber(13) val opaque: PemOpaqueProto? = null,
    @ProtoNumber(14) val malformed: PemMalformedProto? = null,
)

@Serializable
internal data class PemCertificateProto(
    @ProtoNumber(1) val subject: String = "",
    @ProtoNumber(2) val subjectCommonName: String = "",
    @ProtoNumber(3) val issuer: String = "",
    @ProtoNumber(4) val issuerCommonName: String = "",
    @ProtoNumber(5) val notBefore: Long = 0L,
    @ProtoNumber(6) val notAfter: Long = 0L,
    @ProtoNumber(7) val serialNumber: ByteArray = byteArrayOf(),
    @ProtoNumber(8) val sha256Fingerprint: ByteArray = byteArrayOf(),
    @ProtoNumber(9) val keyType: String = "",
    @ProtoNumber(10) val signatureAlgorithm: String = "",
    @ProtoNumber(11) val version: Int = 0,
    @ProtoNumber(12) val isCa: Boolean = false,
)

@Serializable
internal data class PemPublicKeyProto(
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val keyType: String = "",
    @ProtoNumber(3) val sha256Fingerprint: ByteArray = byteArrayOf(),
)

@Serializable
internal data class PemPrivateKeyProto(
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val encrypted: Boolean = false,
    @ProtoNumber(3) val keyType: String = "",
    @ProtoNumber(4) val encryptionAlgorithm: String = "",
    @ProtoNumber(5) val publicSha256Fingerprint: ByteArray = byteArrayOf(),
    @ProtoNumber(6) val comment: String = "",
)

@Serializable
internal class PemOpaqueProto

@Serializable
internal class PemMalformedProto
