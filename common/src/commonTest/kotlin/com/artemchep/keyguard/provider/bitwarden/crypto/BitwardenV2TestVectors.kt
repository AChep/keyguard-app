package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.provider.bitwarden.entity.AccountKeysEntity

/**
 * Captured from a Bitwarden account encryption v2 test account that the official web vault
 * created on a local Bitwarden Lite server; see server/bw/lite/README.md. Regenerate with
 * `./gradlew :integration:bitwardenE2eTest:captureBitwardenV2Fixture`. The account is
 * fixture@keyguard.test with the master password "Keyguard fixture password 1", Argon2id with
 * 6 iterations, 32 MiB and a parallelism of 4. The account signs with ML-DSA-44.
 *
 * Keys are in their encoded form, everything else is as the server sends it.
 */
internal object BitwardenV2TestVectors {
    /**
     * The signed keys of the account, as the server sends them. Only the signed
     * version counts, not the [securityVersion] that the server states next to it.
     */
    fun accountKeys(securityVersion: Int) = AccountKeysEntity(
        signatureKeyPair = AccountKeysEntity.SignatureKeyPairEntity(
            wrappedSigningKey = ACCOUNT_SIGNING_KEY_ENC_STRING,
            verifyingKey = ACCOUNT_VERIFYING_KEY,
        ),
        publicKeyEncryptionKeyPair = AccountKeysEntity.PublicKeyEncryptionKeyPairEntity(
            wrappedPrivateKey = ACCOUNT_PRIVATE_KEY_ENC_STRING,
            publicKey = ACCOUNT_PUBLIC_KEY,
            signedPublicKey = ACCOUNT_SIGNED_PUBLIC_KEY,
        ),
        securityState = AccountKeysEntity.SecurityStateEntity(
            securityState = ACCOUNT_SECURITY_STATE,
            securityVersion = securityVersion,
        ),
    )

    /**
     * An XAES-256-GCM COSE key in its encoded form: the key of an account of encryption v2.
     * It is built here, not captured: the same [seed] always gives the same key.
     */
    fun generatedXaesKey(seed: Int): ByteArray = generatedCoseKey(seed, algorithm = 0x79)

    /** An XChaCha20-Poly1305 COSE key in its encoded form, which is no key of an account. */
    fun generatedXChaChaKey(seed: Int): ByteArray = generatedCoseKey(seed, algorithm = 0x6f)

    private fun generatedCoseKey(
        seed: Int,
        algorithm: Int,
    ): ByteArray {
        val keyId = ByteArray(16) { (seed * 31 + it * 7 + 1).toByte() }
        val key = ByteArray(32) { (seed * 17 + it * 5 + 3).toByte() }
        val header = byteArrayOf(
            0xa5.toByte(), // a map of five
            0x01, 0x04, // kty: symmetric
            0x02, 0x50, // kid: 16 bytes
        )
        val rest = byteArrayOf(
            0x03, 0x3a, 0x00, 0x01, 0x11, algorithm.toByte(), // alg: private use
            0x04, 0x84.toByte(), 0x03, 0x04, 0x05, 0x06, // key_ops
            0x20, 0x58, 0x20, // k: 32 bytes
        )
        val cose = header + keyId + rest + key
        // A COSE key is padded to the length of its kind, see BitwardenSymmetricKey.
        return cose + byteArrayOf(0x01)
    }

    const val ACCOUNT_EMAIL = "fixture@keyguard.test"
    const val ACCOUNT_PASSWORD = "Keyguard fixture password 1"
    const val ACCOUNT_KDF_ITERATIONS = 6
    const val ACCOUNT_KDF_MEMORY_MIB = 32
    const val ACCOUNT_KDF_PARALLELISM = 4

    /** The user key, wrapped as type 2 by the master key of the password. */
    const val ACCOUNT_PROTECTED_USER_KEY =
        "2.bDZNpAw7Qst3NawkW36j6A==|Ja6SsAQtT0pqjdwKnpuSfNBFK6XhoWq0OS4UK4VQrqYWunjryFHAvgIJSnRqfKE5oUKAX" +
        "l/sbF3S2jMBiaxTFxIjgU1tqv60n2tij9h51Zo=|HZxfIdcWpUYIWjHdIsuT4kDSINu93niisHKZZn0xMeE="

    /** The user key: an XAES-256-GCM COSE key. */
    const val ACCOUNT_USER_KEY =
        "pQEEAlAowxjK3Qgs3FXg/iXIHyyiAzoAARF5BIQDBAUGIFggLaNRz23ziXhDjgS0NFRmT4sGog3iQMtv8dqZr6DtS98B"
    const val ACCOUNT_PRIVATE_KEY_ENC_STRING =
        "7.g1gdowE6AAEReQMZARwEUCjDGMrdCCzcVeD+JcgfLKKhBVgYg3Pj/CxJIR9cNae+ymEKc31dyXAzmpFHWQTR+S9SAomtgU" +
        "VOGhOI57soXm6zcjpp9Z91JduafpS+LSZ3CwXtVh5xVWqfcSQXf47PFFHzTFq3jvEVYYdn00Eje390kFnIs0bsj8/zN+7wTl" +
        "gvM6MNRFDOiYFUhqpF/J5m/tuCwEPbzgAY7TEAuJ16/s37SgNFTHeaWYp45YB6/5ub2EYmuDepynWGhZ2dc6yke+zCCEMQPP" +
        "fHy6qO6QlHuZldWAA9Ob9uZQgLKs9+18gBewwkuyQw3SzM8LHkPFyKPa2lHbspHtPpdYL+IO+gxmAfr92JAWIj3+Wt3fmhjE" +
        "uWXpdSC164LGAiOIl4VE2Y9i39h4aWiCeFPEBvSfBmUbZZGFogFtUVno5dszJY2U+AolbFoTHxOgShaP1R/Mvbpa7RULBnJC" +
        "pATLPQ7ttXZ7R9eLXc9sbswdsQ95zdWZdWqpSP0te7mvSF2JEXODxuBf9/bWQY2bnEBNOeIwW5sLfRJbOHycVGD+clXq2Bwe" +
        "xO2dbCmy6hgUB1ftGUlZP5NUH8cgQgx95coXEkVIjxYyOvbz1aXrIWlz5iEtyCh/Z0/euVuvjkcOMVCDRJ5XqJNBqkXJS6t0" +
        "+m71tgnhlz7HQzOFide+AQwCj183PlRUqN3tG/KdYCchfDVTENBWfCBIBAh7ZcA4zG1hJKNGa0eGuV2kZzWGAA1W8k3Kf2cH" +
        "QEavDFAXB1VxOW6ggILSG9bXSnuS4ZpUqeIaJ5/xpU4h02veJJAayht/S73Ymg5XdKvo++7ieQL+FZgmjGXi51Ajm0kp4EU7" +
        "EvhRiQ1vJtOdIWRWDUl8Pr0frIErQ9KRXacIW2g5m6JWbxk19R5ItkqOqjAcHXN4UxgXFoekm2L1sNGSFaERcsvVzgu+THdk" +
        "cepRUrESa8CBCGsLyHR1OatVRZivSaezTmH7Bm4+QmeVH6jzceL4AeXNgVYrcTFvqyBoC53mFBbSrjDnp4p3zfBMK5YvzmRq" +
        "GPVZt3Wl3P398S3n0qsVPuS9sPA4RDByqF033dj8i92HtNZZYFrjK3Zyq35hfFk/DymztY4bAKJZcExKX6s7mK2ypmcPOXve" +
        "kyac1mQjxEJpPcM+7et05Nc68YXFAvCPCZP70VkfGf5NwzuT0UaAz6oGMPC1b7YoVnKqpTHLZlkU8eRypSEkQqA5qn95JFvQ" +
        "YiTitZu7ZgECq6pm6EMTDWayfiggvg2s3d/7grtV7XHJdtdZIRJuONXtmuh2I3TeObDoK1e6pElrIwEe5ak/pcQ23Ebg9pFG" +
        "mSvikO4kuI44ouT+ZN7hLColrMEsIFhXvCuySERmbBj55bBfv48PO1Agrmw3oHIbeE+xop4xoIa3OKMaZc/xExkMUV7R2t9y" +
        "tAM98cKKcB4mRQfAkFQND4gpOvl6ZSYMEBe6+O6FWRWr2L/K2k3dct5Th8omoh3h08M0M6Z1nv5qffPs5N3j8W+4tFkjwGSW" +
        "MjVi0IJWmoBZO1hNY5nj7SbwjDBhBc0iOPE2ellGU9u7MGnZRqJBXP3BHzbnTzU6xJtxdnX8m0AylgEaDTsDOqJl32bKwZ8g" +
        "MEeHSuIOLSabKUOyMvtIqdCEjSKzCyJdczTxd3gwF7JN5TzM2/htlKTGhgzsRQkYNLPEG86AV795PvrpW6k7iFgtDP2Sull6" +
        "Lo"
    const val ACCOUNT_PUBLIC_KEY =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAwejvcyWrKXPOrEut7Xl5TY1zyALYFIEMhybPmW5fF4SP4P34LH6p" +
        "Fo3FfjglMZzlz2ykde5Fpn2z5OH/C7uow2IJRqv653TGa+VQgcVM5frjcAsbiAsXEwrInD6NkdWaYDfN9uEEOAe08W8mYLnW" +
        "0+Z4hAgdwrO7THJZfxAWaEZEpABQrwHes7T776f6n6sSPkSAHx3NYuTAlaJYJD/8CTKRESrKE9gm14VSjKpIDBY9SbZtUtZM" +
        "wzwpkILWEW9tHaenZxyg38BSmLhQ/k7rfKcDBk8SwkYM/Zxc3C2hHjus8J5e+Oq83vqZRCxaSLx889OXIiSG0mEmQj2kmmb6" +
        "ewIDAQAB"
    const val ACCOUNT_SIGNING_KEY_ENC_STRING =
        "7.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" +
        "vHAvshRWwRxeTWCI9WIITkew=="
    const val ACCOUNT_VERIFYING_KEY =
        "pQEHAlCd4aGXZ3HxRDroQ/SuVDyTAzgvBIECIFkFIMpccqLkS9m5nYmgay4MFjCTSNRTH0qOomy6pvJeOx6RftHDgr8SF1Rw" +
        "SATIX136rIoLa4GLsNqsxNBTAXgQU9372pWkfKVQr43xjE3wt0z+VFjP/u9fDg/LFZ9pU4KNKcLom+d0YS5LiE0yfHfaI8qH" +
        "EqI2/9lzjhECTMJMVoYRe5v/ThRNkK7oaPrRw+7HBVZGoc3JsGnueHQv1wefEi3K4ly6PWFc+hMjXN+H14C0axXC2FVlbp30" +
        "g3MEsR39iLBKxX0YDv3+tJDLhDXWcTkUBsMxY9erpZrFEcn7FMHh+AwvAbvLzDNrGh+gB3LJA7SIfN4ZwHbr81MM/LwspQB1" +
        "zyZQfz2SYGpx/VLqc9Ge1BJdW+C3obEqD3p3tm/udk6km9l7J1jwVVxGJhYpZrX5qSK07adVI0Bv9tRJiEaWsHwv73/1TQ69" +
        "Iii5ljdEVfZudYG7xxDi0WBrAnUprM8mlXuqpXXfD1JlfGnvdxb0uoNLsiJl+UiXU8l2GObx7ilWzUXJFn45s+MEhCQFDPXn" +
        "SjPMt/yjwZTEpD7EL1rOLeI1U/i9SaHPV4VvA/gKiVGVnWByYVRGMz9i2LDmu+JVnAp9a+G8zAOeQKELWWm33dK1MVNMJYTp" +
        "hx0eDyGtm2RlgTYd3tWic5PKQMOsDyCPbyVJxX083ZaIzuCEpTxinXpsjVG6xM9Q3lxt86C0+tHE02gCk0bUhe9iSJHozq38" +
        "NQLAR1pzQZW9qjcmQJ3jggkbV+tEj2ORRlBqje6YgalSZbauf+iOf8IlAa9OwtssUW/uuzAnykUCdlM2pqO+PyY/9qbGajts" +
        "BnSdke4FjO5qElIEaasbXho/598de1dfzJiSHtOK+NZhLEVPCcvCFSvRa4BNJre4EIuvd4PffDfHVf9jh1zLDQXcO9WIDY8/" +
        "1hbTi8077bYGJy8t7w4NMSaBs7vHwActFrFo3C+GKu8GYZ5Du1MJZNjFnlFPK0XBRsopYCO5ahnwDj+2u6ZoQE5HYIbliDF/" +
        "S9q5uxOjY1UPevyNq0YWfBmAeyMf6fl4aYk2fHd6SqFmuEBnZ/M6s2tfpVIgbArKcBDbECE+sDU/VIqWVvocR6WZCadwwJHO" +
        "xjlesXuDF9WvZ9hYBEtrbqH0lY/8Axw3hVt7ZsZl/eiFBQBerFR0FluoTgqsjHyaRBp1q74+zRosD3rEjzgIQQnLfCBi7K6Y" +
        "qVjCyGSbZXP/qbGBW7D/fTcniyL5JGJKeLfl8VbXKm1VOpqrAPuxM4lmys1Pp2l+1KQTRxt236NZCEhRFhkZBmOFatuag2pd" +
        "CfK7KqqNORnMUX9HXVCy8p6wE9q2GyuWoyS7dTOtUdSVzQ/K6ifHA6qQPgkwnawPlL0JzmE/Lwsm6WohXY7bXf66koQB9pAF" +
        "0YQbd6SD6sSKHbZ/iZVMpQhLxPLwsYqllQ0xd9e0Lnj+QuEAh5m3nytuGEuIlvPqdBvTZDqD4+Ka9diVso7XYB+OUBO9/qvM" +
        "w7VNRzDWXTAzHY6YpUNZdjxZRJHQx9FQohaLUTI+0gT/b316/rQLitNuyn0UHVRWV2vnZ+qsBrUVzQVGe+nzNHaOt+h4FeWw" +
        "HPAXerQgNBE+RaNl5wYucAqb2nhya34IyctuSpUu0S2LtGcg9dsjFe+QINCRovC50VgDr2WwNMSL3CkmDFQb9ITuCd+/p2kh" +
        "2YEVmXHBbrIR4qy/XsT/RP+3sshM5WzfM2cAMhJiGefR34SCHgNz0XQVF90ij+c="
    const val ACCOUNT_SECURITY_STATE =
        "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" +
        "AAAAAAAAAAAAAAAAAAAAAAAPHi4/"
    const val ACCOUNT_SIGNED_PUBLIC_KEY =
        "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"

    /** The name of the folder "Fixture folder", a type 7 value under the user key. */
    const val FOLDER_NAME_ENC_STRING =
        "7.g1g/owE6AAEReQN4I2FwcGxpY2F0aW9uL3guYml0d2FyZGVuLnV0ZjgtcGFkZGVkBFAowxjK3Qgs3FXg/iXIHyyioQVYGP" +
        "v9CjbmzZ69K/RoivCZx8w+SC0V3LICGFgw/J4vsoCeSMsCShKmWgRY2CtgP3mEX2wtoKcbyYFNPZFK8PZwCZRlS0/F/XaqNq" +
        "jM"

    /**
     * The secure note "Fixture note" with the notes "Fixture note body", as the data of its
     * cipher, and the 64-byte cipher key that wraps its content-encryption key.
     */
    const val SEALED_BLOB_CIPHER_KEY =
        "vWT6Q8z7HVj7TwVdU79FJlI/LmYWn4/834wSt4zUs3Rot50kpRi7Ys28xvuehFjHAnyXJt126JNf7b8+i4Cicw=="
    const val SEALED_BLOB =
        """{"format_version":1,"wrapped_cek":"2.gKC0UFChLok8YtyZrxAENw==|q4E16iwtjwaiy4LF4sASYjnYa4ClyL1VBq""" +
        "fton9vaEbuIJitvGfEQOaPtF6lxmAL38W4m0EvQbbJh7r4TCAYmdgOz+nMjeDJh9GZ3xvYIKs=|GbVFGINhwQhFgpLJoJr66" +
        """OmpDBJ2sgnOacQnBr9Ak7w=","envelope":"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQ""" +
        "EUPiwwa58WNl/R8WBDz1uWF86AAE4gQI6AAE4gAGhBUyLetPx1YshDSRFPd9YecoF/nhOxeF8v1Ow84woisfFGkddjCrxZBF" +
        "GyE897iIIGC+4WpsY4xfFsFcAIGhqZ2NYCTuHAM/pX4sxZuGnBWPoiF7kGIN+B41B8WkPLfDnkr11jTgw3qqx35kBNaJvCE6" +
        """OwbIYlamFnOEkeE77RzP3SHD5ebfsk1g="}"""

    /**
     * The sealed document of every item of the account, with its content-encryption key. The
     * bank account, the driver's license and the passport are captured from
     * send-v2@keyguard.test; see server/bw/lite/README.md.
     */
    class SealedDocument(
        val type: String,
        val name: String,
        val contentEncryptionKey: String,
        val envelope: String,
    )

    val SEALED_DOCUMENTS = listOf(
        SealedDocument(
            type = "login",
            name = "Fixture login",
            contentEncryptionKey =
                "pQEEAlB8+9YF/hHY0/yVHeUNTTWZAwMEgQQgWCBFQEOa/pFEAAoT6B58DijsgXWk6q/FZcsxI9yTaxl20gQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUHz71gX+EdjT/JUd5Q1NNZk6AAE4gQI6AAE4" +
                "gAGhBUzDD7STJEdYUa1mXsdZAhLX5BXcwsQp+KJMZPASLkQx8p1jR8Tplk8fwxB20xJbTACk+aN0aCdL/tKwNK3rLm3UjW33" +
                "llbd6Ylv6YxXxhm13ibOLBzO3l+3061Bfrwaffua3kxA/UWPlclLAz2dvQwQewTXxyxX4CWuOQs6QMDg6GoOINMWB8hW17ru" +
                "yyVX1HW4JmxvGx33XuAR+V2ef8qWSEC5HJuowzfmVY7ajbqmyYnANnv8uZwd/3hYVFOHQ5pOjn5WV4zvddAZL0bcg+TiEd5j" +
                "d5WQqGw0tTZrxACawIq/ZaGVp2juJztT1omlOvDB+X53w+BY+rq02kr3S/TvQ94cHY5KIhQtNUKWfXbbvrcZD3dJspOlQ8gl" +
                "bltH3qOSPw9K48RA9bN1P3DiczKC0xAZcdH/I57+7cNDC01DpxWFFov8Pe28Q94emnI+BKtyvBXJNvrKm8IvYhSrKy851Log" +
                "sBph3lbNqkIwLyk3OAHQDld/TR2ILiHExD0GeECmnJCS9hw2akBPYxy2OcS/yKUa2/qGV5nwAzBM1UshV7b86I94JlClBXCE" +
                "iR/3MvPJnA9PxZkrH6xIJxsSLvtKYmvPHgq/JZ6e4GbYYSlUbtuCB4r8M0zh/Q6Ii9u1vZmLwsMpVCFOopHOkVsKnF3kVtVd" +
                "Babhs7epJW68dnoUTnwcaqSOEwUJbKQNm1IMZdPqsNeyvX3WW1DS7IkacALa4g==",
        ),
        SealedDocument(
            type = "secureNote",
            name = "Fixture note",
            contentEncryptionKey =
                "pQEEAlD4sMGufFjZf0fFgQ89blhfAwMEgQQgWCCDKylnmOFnwxFW5zuoMcbHIGVHmNMvtN65IBCcQE63XAQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUPiwwa58WNl/R8WBDz1uWF86AAE4gQI6AAE4" +
                "gAGhBUyLetPx1YshDSRFPd9YecoF/nhOxeF8v1Ow84woisfFGkddjCrxZBFGyE897iIIGC+4WpsY4xfFsFcAIGhqZ2NYCTuH" +
                "AM/pX4sxZuGnBWPoiF7kGIN+B41B8WkPLfDnkr11jTgw3qqx35kBNaJvCE6OwbIYlamFnOEkeE77RzP3SHD5ebfsk1g=",
        ),
        SealedDocument(
            type = "card",
            name = "Fixture card",
            contentEncryptionKey =
                "pQEEAlCowMrENiYCee4DIDMWr3U8AwMEgQQgWCAj7GTiGpLoZAdtkEo+dcE1IXvURDb1nmJBgr5MFkwrzgQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUKjAysQ2JgJ57gMgMxavdTw6AAE4gQI6AAE4" +
                "gAGhBUwERE1Ub7KW5GXSAtFYtVfDdQTVYfgHPhARWqvn7n9Zxo47a8e2xJ0/vJdRdMt0e7ZkJgZk988RP/6qoF6INw5g1Pom" +
                "EDCodpazNEC9CWckdXTOZWliTwQA1AnYn/NVJ1rgtjQ0n5ALBvFdR7pYmkiILxhqR0ArrevFH6BXr7ZLpzoK1ZBEMhc4hVqn" +
                "zO7vnWbxF34qw3tQbi0zwawNfRJO3sM5kU9aq68Ni7Pz5RfEdkQTjlT7yZafQHSJgK6g1ad3IA0=",
        ),
        SealedDocument(
            type = "identity",
            name = "Fixture identity",
            contentEncryptionKey =
                "pQEEAlA9DgNfh9DDc2LXghdtc1tlAwMEgQQgWCCN6++7mMMffgVYMNK3itZRW6TIrLX1uo5PRa7wFgMxMQQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUD0OA1+H0MNzYteCF21zW2U6AAE4gQI6AAE4" +
                "gAGhBUyq/Z1JPRCH9I/BB0JZASh8dmMJ5yJiIuJr4V03ytiVteT9ST4B+wIse1Ss7kUaWYOCW4KKqER4+3yyA7mGalWQitBM" +
                "IHf0Y3OXze8FEMV8IYoIAdJ3Mcq/uk7eHn+NsO6XarA0Brrj1w02rB3EBKJld1w9JvxRcmMqD0UoyZxJJPFEkUE49hWhbX2F" +
                "mFfw2BKZ4juNS2uDlSSGkL8QZCFu/LUVHMCracu8dGIdWNWm8VNoDA8w7If+zBUX/2g2p4Wh5qNvROzO9EH/IABVnei7Xghm" +
                "uQeaAxX2SxogfKzgEGwpVrB8nGy2ogIyd35ieFDxpYj+REorPQ0rDnuxYAELV5UyW5Mq/REnKXHvd8eJq2TLxzhxvOvun60/" +
                "OFFMNRcJouTySLUF9sD9Ir8VUPHDdS1PDOwy4A==",
        ),
        SealedDocument(
            type = "sshKey",
            name = "Fixture SSH key",
            contentEncryptionKey =
                "pQEEAlC4xb/m59JR1Muq5sg++v2PAwMEgQQgWCAMx6bH2Dyv1YOVwflDJoDXkHm8vxAg0OjSnpvMGor5OQQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEULjFv+bn0lHUy6rmyD76/Y86AAE4gQI6AAE4" +
                "gAGhBUzl74ZyIjJU7UkimVlZAoSL5bbJQILTjO1X1SyEjO+nIc3oO2CkiAeUhloFejzVSvDxXTsKp6RzgWXVfgc4JA2E9ica" +
                "VsKaVUbx/ZdXhht8oY8eAPo2AXUuGalfIRjHdI3gUUo0ji5yHE7P5pJROLmo2qQXkiHtT//L2t/HYuIACxhh4ROuGEyjO22B" +
                "eRXaWNj5Jg0IpQav+fShivhDNYzG0IDVseRXq6kWApk5HSJMYwGG9Cprr0YnfHjs7/X4o1jLt81V3xaNAuHxETIAm/oR02Ly" +
                "Dh3hhgoyXC7W/uD0g5gCftwt2IRIafZ/altTyEfLJX0CK1A3JEPaA61i2yFD+T6umu2csw1SPXK3Qv7xYYUiUMEV30xj68C7" +
                "EyEQpQMQzmxJemd1k4Fep8CrjFUoWIlY/QKjn263tls/SWDwgZWs02Hs3m7Ge4eKlbqimXJzmjUgTUPE4JR0meDclmP8EvQv" +
                "su+p3WqIchQzrGlUzRFxA9j6hU4q4+Sx26Ed7FmT/cr5SmU+oK+3HdnrZHxkGl78frMwfQyzNIIpLJrNMWDvNBXFv+R2XW2+" +
                "yTgEjJyHkeO6ijexfm8K3Ebab/wJOKZb6onncptj/Te2seaOppQecN8X3j6W/hNInFDoguHSKq5vsPAzDWZ0irZVpEL6EKuK" +
                "ahuMJ1kS6eHR7U1wNvcNZ7HZ++2A5+PaOVNPvtQw+ze7K1Jhdet1sl5n5DSW3kG0zSaU+g1e4mfyXwb1VNyQMsxblNv+fVMq" +
                "jodQPA+pIkthMlwrlkqySFIz5dsKDlw2F0F2g6IKy4G4WatTKDIjeFmx9qjFGc19c25+IH5+92VSeR9+xoNw2o2PPsvN8w2Y" +
                "/ulR/RC5UIY5REkS1g5u8A==",
        ),
        SealedDocument(
            type = "bankAccount",
            name = "Fixture bank account",
            contentEncryptionKey =
                "pQEEAlB4lrKTOB4B3m7NWNYF6WtqAwMEgQQgWCDqagLdWIZGi6o5iJVXVsoy6gAQSZpQrDeAFl6tb4USTAQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUHiWspM4HgHebs1Y1gXpa2o6AAE4gQI6AAE4" +
                "gAGhBUxWc/HJXwjZxBKMNudZAV2gzlpXQQ9Fk6Fr08HuYmcZ5wSK3Tcb7PHG3Ebbk6b8TkFfBP/Wt19z48FYZ7M+df8DcYNl" +
                "3yfPMTiJkhWmrZehpWPATQ22ymcqXqzf/thL4Tz5E4G0hKtbF/p5OszD6jM8/WuqGjfCkESDx22DNUMId8EAT6XE1D3QecVt" +
                "7WOBUxnDMS2W/z/mrrIrsDgWt9yYfcKz5Pm0+IundpDfFX2/e5VQkk0Pdf5ZMyFd/SKElwliboX15+u7kwDQ1ARLvOfOPYyX" +
                "04e246s7QM68gJxl0c78grCtdsQBkHR1VoPL1FGi98ckg0BH1WGBInQK+e9GK/qMCCTDZ6qYV+DmFaJLFSs/oc/wEe4JHsrZ" +
                "x3iECGa31cW0nrM6NYkTC70IA+b78b1GMB6ViZL7yp/n0UcHoVvuFAM1pELRlK5pSeDCDmfgVpdSi2OKsvfJqMnuH0S7omSB" +
                "QKlCPfoZv56Q",
        ),
        SealedDocument(
            type = "driversLicense",
            name = "Fixture driver's license",
            contentEncryptionKey =
                "pQEEAlApcfORt8FtpY/8dGcrDi09AwMEgQQgWCCs8TSCRM2IeDApKQn2yFla8VLJViDDyRD/mnED0nee1QQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUClx85G3wW2lj/x0ZysOLT06AAE4gQI6AAE4" +
                "gAGhBUzw/O0p5jBvClpb1lFZAXZhilR7680QgJe9TvpTRTCUy1pi98qBohfFLq2u2LA2tY+ydD/JdCRvZIhA9anyoY/dLczV" +
                "2nWAiGeBDY3n418jmke6aeDhU9cEtfACD+64NbrLxWu4cwh21VUtFl1pOqpc8IpiWUtaqQz3O/wung6M5irH0uegeYAU8Eg9" +
                "0BxfPFb9+1KwUZbJ9ttLYC7UmH3tG+q38vWTlaN3suHilCf/TTogVQopO2BJr3a02+RxBoubQ0QspA06FBXCZRvK1FnnOur4" +
                "rjsAAI1nSETgzHucvDCF5ZjcbhV65GFuyHrrJr0rYGLvCwUOfO++04Dc5AJWgPO9bG9BMWZpOFjqbTD3qjwuhhlQRimukLk1" +
                "kMJqlMnd+uOHDFR5h9pBR9meMt+Dev1jU5gkWUDCuZSAtwhl8mS5d2BvhGBIPTLFbPVMJde1s+Eae4JCRDotdqv9SXCjVFRQ" +
                "svky/uSlGcJVH/iTFwbTq9AOAazYlQwCNBVJ/T2mc36K+g==",
        ),
        SealedDocument(
            type = "passport",
            name = "Fixture passport",
            contentEncryptionKey =
                "pQEEAlCnYyUvZkugjmSoAQlMw0nKAwMEgQQgWCDATooqc7fMP8o377nHEugiHDYcCL5DWrRlknfzTTKELgQEBAQ=",
            envelope =
                "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUKdjJS9mS6COZKgBCUzDSco6AAE4gQI6AAE4" +
                "gAGhBUzuhL+F6KT1oGn9OspZAZIfo4uJ2unDojpvrea3phHapiyRSwOZivvTp6hVqdr5MZEoqnN2H3yy6vTZUEhxX2SNl2PT" +
                "HLNRTlqljIoWfFFf8Pmb/F+Z1G+CqA46MuZfrt5YjxABnwoVvE2okZiUwvBRK25rblSKdLJeLgcJfbJ6ckIuawekChS/6tnN" +
                "BfGte7C2FMk4KUxOhRvB629AtocwVMZGXTKH6meHTTcsWG1vRRIysJcFSFQ3cGfl01OebzuOJaN2ksfGnSBYQzDc402tJO8l" +
                "ta5ax0najy1orJw3RGOqx/EGhX+dGHosKtN6TvaCAgiySArjIELz6ZEzSRMMU0xQ/H5cKnvZ4uGsxGXRhyMxePJCCPtvjhMy" +
                "oNpgLSvgvOG4ZbKAvBscGbnbO6EFocbk5Yfmm5oMIcoqr2OhX8dHxR/iczvn1dorsWR74ngOy4e91OYiwI8vjPCevGeVmHGI" +
                "0bhDe7d2zy/wVbYo9cS2sEMvAikGOKNC6ftDZRPhY7IVh95dEnCKiUtZ2lIRHm2tmOdaa95o8P6Ll6zXeAY=",
        ),
    )
}
