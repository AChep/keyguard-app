package app.keemobile.kotpass.resources

internal object CredentialsRes {
    val XmlKeyFileVer1 = """
        <KeyFile>
            <Meta>
                <Version>1.0</Version>
            </Meta>
            <Key>
                <Data>AtY2GR2pVt6aWz2ugfxfSQWjRId9l0JWe/LEMJWVJ1k=</Data>
            </Key>
        </KeyFile>
    """.trimIndent() to "829bd09b8d05fafaa0e80b7307a978c496931815feb0a5cf82ce872ee36fa355"

    /** Groups the digits and breaks the lines as KeePass does. The hash is the start of the key's SHA-256. */
    val XmlKeyFileVer2 = """
        <?xml version="1.0" encoding="utf-8"?>
        <KeyFile>
            <Meta>
                <Version>2.0</Version>
            </Meta>
            <Key>
                <Data Hash="FE2949B8">
                    A7007945 D07D54BA 28DF6434 1B4500FC
                    9750DFB1 D36ADA2D 9C32DC19 4C7AB01B
                </Data>
            </Key>
        </KeyFile>
    """.trimIndent() to "a7007945d07d54ba28df64341b4500fc9750dfb1d36ada2d9c32dc194c7ab01b"
}
