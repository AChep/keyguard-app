package com.artemchep.keyguard.provider.bitwarden.codec

/**
 * Item sends, captured from two test accounts on a local Bitwarden Lite server. The official web
 * vault created the items and shared each of them as an item send to `recipient@keyguard.test`
 * and `second@keyguard.test`; the note as a one-time share. See server/bw/lite/README.md.
 * Regenerate with `./gradlew :integration:bitwardenE2eTest:captureBitwardenItemSendFixture`.
 *
 * Both accounts use the master password "Keyguard fixture password 1" and hold the same items:
 *
 * - Login `Fixture login` in the folder `Fixture folder`: username `fixture-user`, password
 *   `fixture-password-1`, authenticator key `KEYGUARDFIXTURE2`, website
 *   `https://keyguard.test/login`, notes `Fixture notes`, a text field `fixture-text` =
 *   `text value`, a hidden field `fixture-hidden` = `hidden value` and a checkbox
 *   `fixture-flag`, checked.
 * - Note `Fixture note` with the text `Fixture note body`.
 * - Card `Fixture card`: cardholder `Fixture Holder`, number `4111111111111111`, Visa,
 *   12 / 2030, security code `123`.
 * - Identity `Fixture identity`: first name `Fixture`, last name `Person`, email
 *   `person@keyguard.test`.
 *
 * Keys are base64 in their encoded form; every send is the JSON that the server sends in a sync.
 */
internal object BitwardenItemSendTestVectors {
    class Account(
        val email: String,
        /** The unwrapped user key. */
        val userKey: String,
        val securityVersion: Long?,
        val sends: List<Send>,
    )

    class Send(
        val id: String,
        /** The remote ID of the item that the send copied. */
        val itemId: String,
        /** The unwrapped key material of the send. */
        val keyMaterial: String,
        val json: String,
    )

    /** An account that predates account encryption v2. */
    val V1 = Account(
        email = "send-v1@keyguard.test",
        userKey =
            "+YtjVwatLFMHs751zVdAtSB2/2o2UgQsUmsXdGZYrjinUzU88y4F9xr8TAOzgMmK6i+tSeq643NRRXzNHxfZwA==",
        securityVersion = null,
        sends = listOf(
            Send(
                id = "7fdd7b1b-e6f5-438c-aa6e-b50100ff612c",
                itemId = "1a6f54d4-c4d8-490e-81ba-b50100fc3561",
                keyMaterial = "fxG/F5op/1pIkQNKx2G1tw==",
                json =
                    "{\"object\":\"send\",\"id\":\"7fdd7b1b-e6f5-438c-aa6e-b50100ff612c\",\"accessId\":\"G3vdf_XmjEOq" +
                    "brUBAP9hLA\",\"type\":2,\"authType\":0,\"name\":\"2.bq1F8BxAXVMs78tZVoRQcw==|jBKqX9SAIhz6/1ZRIJn" +
                    "Tv7GhG2XSU38tEA/58KeY+kWJW2bqrbEULOs7cpdudXpA|uwL1bf7Gn57mrdDZGUshAafN7fju2jLopZZF9RZll7o=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.05+b041tLDZsuVQ7UMUeaw==|n7O1riZUavv95uGIyk4pbXhkdKNLFt" +
                    "X3CCLYBcZRu+mK4/auQ8S8vpY1zCn4+t1pyZ3n9IQpikTpsSqQbbhALK7sarOfDChrofIKmRxAG3o=|GqkSpwk2LNoaDGEaQ" +
                    "4nZtyTxCWK0fW90zR8iFjCg8jQ=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUK4llG8jyN1v5SuWm5GspU06AAE4gQI6AAE4gAGhBUy0VlBL/Hogme3GfFhZAaTHny9QDqZQ9Ai+y6I" +
                    "Y4N+zRTHXaKLw9vSgsCmSWKHqPCYAUs7AuwaY3XUz8qrC1SktDQJpS1SNm5FtQZOHrOGAktRrqypmStqZEPXUHltZTcRcIxz" +
                    "nHuZmkbTuH0DCZnMwdfGXu22gCrz9NoL+gcmyjgOgG6RCE2rtDO0LNes8160wH21z2kwGf8IQH3MzSqC14vGxhdvVjsrkHKx" +
                    "Mzf8IsdZ3RT60rozL2af7VDupQN/3UBATnt9ScfdUnVQJl3ZuAHCXJcpkIzg1bqms+yDuShvafkbyrUwELhWkpaFWwuxAKDG" +
                    "kNBhsn8FPt2UolPt2kq3WLZd3ZaUP86uC9uMm65jb0V3FJ2jXbYuwQq2qBIlJJHERN7jCEQYyqAELZ7mUXS1IKn0lsfSzGI1" +
                    "bf94nn2nlZHZdifU0ZhXjDv+ZxXPE6amhmQiEzLV2XZEBLhJf+27xvUw8R+vYoTvs/XWJ6q11xlldcURbgVUhZzRX2h8mcS+" +
                    "uwrMcYH3wOXJwiRUzWYYPIhjh56rcRXX9q7B8ihkVowtpHiQfy3ZUlDg2uSmJ4PM=\\\"}\",\"metadata\":{\"itemId" +
                    "\":\"1a6f54d4-c4d8-490e-81ba-b50100fc3561\"}},\"key\":\"2.51sn9w70eIfg32w/xP4Rzw==|jo+IqwppC/5Ia" +
                    "1F5iLoswdPVpWrRcpXTerDPDyY6AY8=|FxDm4NKtTMuVgkn5A9jFrUbOJ4SRn3VNrOH6HlNpeGo=\",\"maxAccessCount" +
                    "\":null,\"accessCount\":0,\"password\":null,\"emails\":\"recipient@keyguard.test,second@keyguard" +
                    ".test\",\"disabled\":false,\"revisionDate\":\"2026-11-13T15:29:48.4748607Z\",\"expirationDate\":" +
                    "\"2026-11-20T15:29:48.433Z\",\"deletionDate\":\"2026-11-20T15:29:48.433Z\",\"hideEmail\":false}",
            ),
            Send(
                id = "8ab279c7-cbae-4dfe-9b05-b50100ff7de3",
                itemId = "61f86278-3323-4bbe-a566-b50100fcd4dd",
                keyMaterial = "JAGfNqTjxm+J3NVrG9Io3Q==",
                json =
                    "{\"object\":\"send\",\"id\":\"8ab279c7-cbae-4dfe-9b05-b50100ff7de3\",\"accessId\":\"x3myiq7L_k2b" +
                    "BbUBAP994w\",\"type\":2,\"authType\":0,\"name\":\"2.VtT+EPy36vHLvWw6oXQ2/g==|ap5zoCggv3Kh+h0oENw" +
                    "cH6f0KhURzCUc6m0zYmUCkqBkDE1W8U3LJG5QVNl0EpbI|PTFnL3kvXrUVd3cy7WOOc99RJjc8EnjtCeGT89SOwBs=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.mFweMeWjfVPOvLHdWy6tHA==|zSjZYLMMP+agJMBPNgOE8pwYdZxng4" +
                    "72tFeze72UocwmjHgNPupwX4lCOWsNLFMlxjUS93kW6FOkFtBg7nBfB3bhvoze0EndT9us+Sr4rZ8=|X0rX5tHaoEIhl/9zO" +
                    "ZG/mSK1L77W+HpX0Ggih0X/c/Q=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUC+crIw6PLCqqeIlEwcAyMo6AAE4gQI6AAE4gAGhBUxyDKZy9YwIrZK4PKlYeR0ugXEccAoc1/d2+wo" +
                    "pU/ODbdibSD1Dj4BKNESDHP2/P2B5+pOHVwDBRA9cJFG/ExrNON0Fp9dKlWP0Ka9vWtWKd0mZe6cOfsFTZ5hsrbwhcGIdNEx" +
                    "IesYz+VhXd1nTcMWC/BR+ONFcfz3cQY8xz/4xbxM5h8qC+hY=\\\"}\",\"metadata\":{\"itemId\":\"61f86278-332" +
                    "3-4bbe-a566-b50100fcd4dd\"}},\"key\":\"2.UOr77lF1Rj+dtF5fSpjQdQ==|aUYiqMNDLL3TGd/sDQr2gJzmLPLmNI" +
                    "FsfAmz3M3H8HU=|471i0rIoGFCtitkdgQ7xLblzvHmfA0vjD765orLuNuI=\",\"maxAccessCount\":1,\"accessCount" +
                    "\":0,\"password\":null,\"emails\":\"recipient@keyguard.test,second@keyguard.test\",\"disabled\":" +
                    "false,\"revisionDate\":\"2026-11-13T15:30:13.0172951Z\",\"expirationDate\":\"2026-11-20T15:30:13" +
                    ".003Z\",\"deletionDate\":\"2026-11-20T15:30:13.003Z\",\"hideEmail\":false}",
            ),
            Send(
                id = "df3adb21-3b22-4bc9-aa57-b50100ff8b92",
                itemId = "e63d0073-4500-4c08-a304-b50100fd56a1",
                keyMaterial = "1pSr3LT/m0zXwhd6+HlE+Q==",
                json =
                    "{\"object\":\"send\",\"id\":\"df3adb21-3b22-4bc9-aa57-b50100ff8b92\",\"accessId\":\"Ids63yI7yUuq" +
                    "V7UBAP-Lkg\",\"type\":2,\"authType\":0,\"name\":\"2.rblPEKUU66U+soL+OO4S1w==|N1sqAEo6AgpjY8ShokH" +
                    "m3F0v4RfDMM61t0oo0h9AYbypOmzWVBsgyHtJ9mWeG6Nq|AiOdsVqsMKeF25umAYPUBOmYjsAcZujLN7Vp2LhhCO0=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.gh9MvwY1Vq745tgjsI74vw==|19QRboeLVnuINH+KlOAzcUYNdNbLFH" +
                    "zC/0wKkK4bwk/Uye9CvBsM44dcFUQi6/svAPm2Woew3AG5NkRspX98ghyXVOIDYHROodI6vAsjeEw=|Qnb3rudL5eeH+sLDD" +
                    "myHv+EYvYizLmIPRWzV8BudT94=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUOgybneFOV7bg9PwApegung6AAE4gQI6AAE4gAGhBUzI4JKxMjshLp1BJhRYtQf3KZutzsFxDKkKppE" +
                    "ufppXDG/EEok7Npj07l0UfHzrJrIYYpdv4TW8xE7oZBOMz2W5HF8ZJ4eImjiE9jZiyGhow/1L8jIAoXZ4OywDcoIwHjCGlEw" +
                    "maoeyRzc4nS/VzPvDvEX8t24Wbpg/7WRPH+eYYkftVjUyQ/PG87OPBz6sxbWj5pZVrxMMjZGOmSIqTSxIuAfm7mCmWSSjZ2p" +
                    "0rMoR5rr+b6mYqOaXGhWNCQQrzxTWbow=\\\"}\",\"metadata\":{\"itemId\":\"e63d0073-4500-4c08-a304-b501" +
                    "00fd56a1\"}},\"key\":\"2.EEvvK1x+NIOCJC81rjbjIA==|1u9MjXBNSfjRkrbcbiO8+Ab7Fyk/8ycxuMsgQB6ntiU=|3" +
                    "lWNjMC3CrboevKvVqVxXPh0uKVBdTydbzRkNZlwRzE=\",\"maxAccessCount\":null,\"accessCount\":0,\"passwo" +
                    "rd\":null,\"emails\":\"recipient@keyguard.test,second@keyguard.test\",\"disabled\":false,\"revis" +
                    "ionDate\":\"2026-11-13T15:30:24.6921921Z\",\"expirationDate\":\"2026-11-20T15:30:24.686Z\",\"del" +
                    "etionDate\":\"2026-11-20T15:30:24.686Z\",\"hideEmail\":false}",
            ),
            Send(
                id = "cd1dd341-9969-41fe-9bd8-b50100ff993e",
                itemId = "f566ccc4-ac8b-4f15-b8fa-b50100fe9819",
                keyMaterial = "nxboZ0lLc3Ko97e1IgrW5A==",
                json =
                    "{\"object\":\"send\",\"id\":\"cd1dd341-9969-41fe-9bd8-b50100ff993e\",\"accessId\":\"QdMdzWmZ_kGb" +
                    "2LUBAP-ZPg\",\"type\":2,\"authType\":0,\"name\":\"2.TABiU+1dzVksmo1UBnVOKw==|x+iTGCFcuEpFh1x66gf" +
                    "/6Kjslt1X69TI7kEAFoThpRtRLjc+0AX/cFPaeUjywlvC|SVDRlxYEZIAvduLj1+E63aPmD42URvhbCmocqdCejlc=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.HNwjcJns0Lae007gs3Ftbw==|AOAgTjaj2HVaZcyBIOU4Isnb7FU4Xr" +
                    "AMwH/yRPHhP0ZXUZ3DSh2UsUpvYwol6tlTrG/wdz2Fn6kUhjCNK2XvVLaQAi5KQsQS9YMQIJasWEM=|8D61WV6epZmKnRZTv" +
                    "I9WbylJC6h4D1tE6fSXPqmmwtQ=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUDp2gtcmoNnPLwbw4pa5L5c6AAE4gQI6AAE4gAGhBUy41jsQX/vef+d7W9JZAShA2JM8krrKfwH+Ygy" +
                    "swRaTy8/uXNhc56wTus7YdowEO+yuhq6Uwqj7XXWr7zJJyEHcG0DaSJiEREzXsY8djhNDSEaOCSj1fM6dP+ybOecojq99Ftd" +
                    "d8UcFnxzKKDUYlHHxYk6NswusUMCMtJm4/XObHZ9qAyzme5FLZUrmINjxlb5Lo+UnHVkxCk8YdXMQefo228M8FJjYlRRHWtD" +
                    "YXjc8QzJUNU/GrXlDw7NauUru2BrXTyN5UEOGeG76HSGlli8m9i6HsUKe8biXBrBvJkGgN8b9IrUqgbWUGmHhUV461qJrgY/" +
                    "i7SAXhaT3q4a99aGaGz/L2yss6Av2kNZFxDoMTnjh5EASG1zpWLGHKx6jyQMsZGqew61Npmj1MKId9oWQoVXMIYDtZA==" +
                    "\\\"}\",\"metadata\":{\"itemId\":\"f566ccc4-ac8b-4f15-b8fa-b50100fe9819\"}},\"key\":\"2.UvpS9KnI" +
                    "CyTLzpJbKBTk8g==|Nv/ZTtwNYu6kmhHivNgi5DI+fqlc8Ff6TTCbZp0kfq8=|H7X5mnXPu4k3JguUeXUnCPsa0mAaspuT2v" +
                    "Q0yo9w/nk=\",\"maxAccessCount\":null,\"accessCount\":0,\"password\":null,\"emails\":\"recipient@" +
                    "keyguard.test,second@keyguard.test\",\"disabled\":false,\"revisionDate\":\"2026-11-13T15:30:36.3" +
                    "576495Z\",\"expirationDate\":\"2026-11-20T15:30:36.351Z\",\"deletionDate\":\"2026-11-20T15:30:36" +
                    ".351Z\",\"hideEmail\":false}",
            ),
        ),
    )

    /** An account of encryption v2. */
    val V2 = Account(
        email = "send-v2@keyguard.test",
        userKey =
            "pQEEAlCRmOUNkeMynin+Xu0UDl8mAzoAARF5BIQDBAUGIFgght+XpjtZrTtEawLwdzHiJ6jeALX7CSBAx3kip7lLNawB",
        securityVersion = 2,
        sends = listOf(
            Send(
                id = "6d35643f-19fd-46fe-8f21-b50100ffb2f2",
                itemId = "327343d1-3c07-4453-9ccb-b50100fc927d",
                keyMaterial = "yDzZ38rxh1UsAwF+l0JrCg==",
                json =
                    "{\"object\":\"send\",\"id\":\"6d35643f-19fd-46fe-8f21-b50100ffb2f2\",\"accessId\":\"P2Q1bf0Z_kaP" +
                    "IbUBAP-y8g\",\"type\":2,\"authType\":0,\"name\":\"2.z95dTc7G11E0BCSPO5KooQ==|2ufk6c25PUXS1OV4/YS" +
                    "Tm5tQMPMNmhm1xzrBDMg8+NJg6J5bcRhi4bS+qTS44wcO|48Hb3dtF2fQfH2qBD5LeOCSZ/gvGYOZsbU4UaSoYxpE=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.4XZVTV18WHrz3IFL1bbtsg==|Zm/dwUod4G7Y0E2U1ZT8CJpUyAbyZv" +
                    "ZsvI0zbfJJS/kW/0pDTmZeGEHcESO/2zaq8G/Qj7Hl5g+LHku7+YuOCMqa8dpB99cL3CybfBqqgJs=|hmVM5sD2mMAmVMUPc" +
                    "M5g/6o8qZyrLCDHQyua3LiO7fc=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUFNlhFv+9P8k5p1qRd2gqSI6AAE4gQI6AAE4gAGhBUzt9MG4lUGIqlDgQqFZAaRZZJHoiKXeWm8p40B" +
                    "8e4RlaSsQ2mbtZr165XXvfhdewbJR6qMpwisr0BnT80GjBlVGAu0ggq6mNQ8JHmFdod4uFLwFUEsLidrfqu2Ni9sGy+8/Fkz" +
                    "nEfl5gzACU4IoCSI8leTC/WY8+JLn3riKe9WxfrxIIxXmQFgVv2mwKFTn0YHWV/SGtMsRy+dhiVCtu4BlBPfW4UY3McAdNEo" +
                    "OK6FGbXGAVHZQGb0XlVbeacoov2aaq7Gog1N/pm+aZSlmQvUieCCoTdnM9CzYzSvuPNSNUPh71qSQnjpChDR+4T00mWPzhNA" +
                    "bXTk++XrxWHutTLrcOSHvpt8jl8hrv6z7rLN99u7wLq1X6RzQyBDRndhdz39ypM3/Tjqm8Blu7LuoWqkWKhS9hz7yHizhE/0" +
                    "eadVGOTCBJhEPXYw0d1o31Hzvk69qP1cA3lMB87Ji0zgQEcNPWFujy0cmk6hYpqq0VZldP68pcOBHPLf4EC8sr9zllTKKqA0" +
                    "nXRU7Ixp9/gKtkwNcXwEn9m+es+k43WY2PXO3kNagvbATcM2wBJ9xm4iYmFxhRZk=\\\"}\",\"metadata\":{\"itemId" +
                    "\":\"327343d1-3c07-4453-9ccb-b50100fc927d\"}},\"key\":\"7.g1gcowE6AAEReQMYKgRQkZjlDZHjMp4p/l7tFA" +
                    "5fJqEFWBib2w3zK2QvH/iZJzJSo4Jbo2OYFbnkIJpYIFvyljpSeFalGo9Hcs2dKoyCSDMcalNDTXIrc3tKcBuS\",\"maxAc" +
                    "cessCount\":null,\"accessCount\":0,\"password\":null,\"emails\":\"recipient@keyguard.test,second" +
                    "@keyguard.test\",\"disabled\":false,\"revisionDate\":\"2026-11-13T15:30:58.2944581Z\",\"expirati" +
                    "onDate\":\"2026-11-20T15:30:58.284Z\",\"deletionDate\":\"2026-11-20T15:30:58.284Z\",\"hideEmail" +
                    "\":false}",
            ),
            Send(
                id = "d10809cc-e378-4e80-8d58-b50100ffc0ad",
                itemId = "d452be0b-ffab-445c-b6f9-b50100fd1191",
                keyMaterial = "h+zSUnYzeyVQxCmRcCb6hQ==",
                json =
                    "{\"object\":\"send\",\"id\":\"d10809cc-e378-4e80-8d58-b50100ffc0ad\",\"accessId\":\"zAkI0XjjgE6N" +
                    "WLUBAP_ArQ\",\"type\":2,\"authType\":0,\"name\":\"2.+F61R/GCCeJ1XxK2lpVjFw==|XJSF2pQ5wBKbJsoX+D0" +
                    "G6jeFS1oW5ogM0MRqkapEPfBjSREUHJlZRtpzMVh0cp3/|qmIDpytF+K+cYKp0UDNBlfbP0nVv+sW3QYURfArJloM=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.Cz9bz6HdINAAbKXYip8O0g==|u4FfnAOkdZYJHPFcjvuIqMPAyiNxGC" +
                    "7XFd8r56KQwLHjB9j0m4k5wgSwMm3F3SkB9CcCqkHIQpda994WFJVaPT7gEAB+Risl8+50AvWzvKI=|VIGiieoAnswAG97Oh" +
                    "XOo3XR93CRl9Pkant9fe/Si+LI=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUNiuHS0WzjTejJq0IHkA8Vg6AAE4gQI6AAE4gAGhBUyve0Mwb6GgXyKMyEBYeesFdY2nGv8XEBC30dU" +
                    "nOFgEsL2DhDwNx8roTEOUhBpUCMfT7+Whmtx02VSHBj/kgy9FnGVpucYt6P1MQlVlmlg2LBW5uht65uYs2XbjwdR3zwLKheD" +
                    "c89zdMjGVrM7PeV+oG2QFoHhcXmTf8xuc13hessbpDn3K3lc=\\\"}\",\"metadata\":{\"itemId\":\"d452be0b-ffa" +
                    "b-445c-b6f9-b50100fd1191\"}},\"key\":\"7.g1gcowE6AAEReQMYKgRQkZjlDZHjMp4p/l7tFA5fJqEFWBg+gLsT8Nc" +
                    "HyhDXW9z23fgo2os39nzSfPVYIKZOzXRrcGxyiHTh1Q8hS6jE12E7itBvUR6Co2wbsds4\",\"maxAccessCount\":1,\"a" +
                    "ccessCount\":0,\"password\":null,\"emails\":\"recipient@keyguard.test,second@keyguard.test\",\"d" +
                    "isabled\":false,\"revisionDate\":\"2026-11-13T15:31:10.0090139Z\",\"expirationDate\":\"2026-11-2" +
                    "0T15:31:09.999Z\",\"deletionDate\":\"2026-11-20T15:31:09.999Z\",\"hideEmail\":false}",
            ),
            Send(
                id = "845c3759-8cce-4022-ac7e-b50100ffce58",
                itemId = "f457ee2b-e9c3-4a01-bfdf-b50100feb5e3",
                keyMaterial = "7/azX9aXekGgOYcXGF2xog==",
                json =
                    "{\"object\":\"send\",\"id\":\"845c3759-8cce-4022-ac7e-b50100ffce58\",\"accessId\":\"WTdchM6MIkCs" +
                    "frUBAP_OWA\",\"type\":2,\"authType\":0,\"name\":\"2.WEGQg9qysRMzXhRZQEoI7Q==|9dDAz9uQ/Tq5EzInPLT" +
                    "dJtr+wvctYwCxjd31NlMG4n9XZDArAfjC1oyyRkLWns2t|Vo8eMVW37DeP37/QE6lLwlE4p6F7Yej60dBt+diqOmg=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.8/K3b6MxWFpPudcVFzeZVA==|TdGRveUNPK+yUVKFABj2j/0hxV4cfK" +
                    "7ko3aIeRUSUYLZ6z1OjSQ5JXumftszV1zWZZcgooVNDlE0qw93z35LEno3mlIgpDEI7Ah/iY5HwXc=|Zc6NiO4w6XkrpBXf9" +
                    "59rLFIMl3PWSXDjyxHJFFNRRnI=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUMElFyVXjvsxxzMHWnWNFoc6AAE4gQI6AAE4gAGhBUwHtkxuhcDGvNX18kNYtX5DdvJrG5vmTQJszak" +
                    "btZCkzn+cmZEQoxK7A5aStaYYUFGkD6PtSbn6urmH0zH/4PpJ3EAWPekAZR02lxSaUv0qi53cUTYl/yTFqqYG9vdZpn0JlW5" +
                    "9wJ2y47Okehdv1jqDPdAXwhO6t/a6KgPGSTGBt+KW3hRg9T/b5ATVp1AdXNMGWOeRPvks90WhTQEsl17ac6L3fLE6PFlxefQ" +
                    "nf/Uq4mCPkMlaVRbQjt8AFkoRHLajXrM=\\\"}\",\"metadata\":{\"itemId\":\"f457ee2b-e9c3-4a01-bfdf-b501" +
                    "00feb5e3\"}},\"key\":\"7.g1gcowE6AAEReQMYKgRQkZjlDZHjMp4p/l7tFA5fJqEFWBjmJjUC6/6e3Y4tIX6QWOp0wuc" +
                    "ApZxh6GFYIHWv4wXorSfYrzA77sm7ydIGNuQc5bIuA3BOpjWkAe3d\",\"maxAccessCount\":null,\"accessCount\":" +
                    "0,\"password\":null,\"emails\":\"recipient@keyguard.test,second@keyguard.test\",\"disabled\":fal" +
                    "se,\"revisionDate\":\"2026-11-13T15:31:21.6734609Z\",\"expirationDate\":\"2026-11-20T15:31:21.66" +
                    "6Z\",\"deletionDate\":\"2026-11-20T15:31:21.666Z\",\"hideEmail\":false}",
            ),
            Send(
                id = "bd1ffecc-5d8f-416b-a406-b50100ffdc0a",
                itemId = "512231c3-6f58-4c5f-aeab-b50100fe726f",
                keyMaterial = "XZMrvAxkD9sVGQZ3Ggb5Hw==",
                json =
                    "{\"object\":\"send\",\"id\":\"bd1ffecc-5d8f-416b-a406-b50100ffdc0a\",\"accessId\":\"zP4fvY9da0Gk" +
                    "BrUBAP_cCg\",\"type\":2,\"authType\":0,\"name\":\"2.XjX2iJ9ishwSUSqvNCfoqw==|IQ1K1dBDvOzTuW031EW" +
                    "ErwgYwxTUBmLC7t2x/fBMJmxF640sgEqU+UMsYbpNTq6o|qUty3ipsBOqMNCtMES6Kp+77S0bzGSYxjagtjSrmOEA=\",\"n" +
                    "otes\":null,\"file\":null,\"text\":null,\"data\":{\"encryptionVersion\":1,\"data\":\"{\\\"format" +
                    "_version\\\":1,\\\"wrapped_cek\\\":\\\"2.ODtUl3tTF428UwiMF0+55A==|YCLa0N38GkbZbENiAviEgbg8/DTLfC" +
                    "l5hsVuUrLFSOCH201H3FMpAG2EY0EAyAKT6lDE987v0UrM+RG6AZYnfYGunieVNmmWU9WRRGxdzx8=|DiSgH7y4mMBaGvCBS" +
                    "4jeQW6/+Opa1SaHQ+G0h1Aq9M0=\\\",\\\"envelope\\\":\\\"g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4" +
                    "uY2Jvci1wYWRkZWQEUBgHCLOor5Gi6bDe8quLfrI6AAE4gQI6AAE4gAGhBUwR3Y/BVL6BLaBAhldZASgwthPZDOtK1sKGtHI" +
                    "ma80qN7YSlCb876qrQjFnHvgnwZty8b3G7kzPDTsyEVo0eQhKBIH9OegH+WhUDidchug5kaNUUeyGjXOFlm06LjuFA2RFSwg" +
                    "7KxPRhNkqpIyFjTpspHll+/fU7kZUJGZH05hmLITsbwMDzo1jVD2xBO9DXxI17omLHlDU8id16gBtNfy1qb5gcBm7ZTp/kZg" +
                    "riNtOK2UwyeIOzeexpbGzM6H0nmom+bEqWd2jm6t63UD9HxiZYO0PNbx41O0Bn0aVatvrdUI5TM0YcgKkAH8K0C2gAj3zBhR" +
                    "4+HNDs8kWmjUTlA18FyIzn9I7dvxXkBZ7u8gO7+kcxSmejXwZG0IZgfYQg3Y312Vcy+3bBJGyIdkGN9LivvWxZnuT3A==" +
                    "\\\"}\",\"metadata\":{\"itemId\":\"512231c3-6f58-4c5f-aeab-b50100fe726f\"}},\"key\":\"7.g1gcowE6" +
                    "AAEReQMYKgRQkZjlDZHjMp4p/l7tFA5fJqEFWBitSxdWJXc6RKugxyt4B16nf6BI1BxY0glYIMWRt+nEVhRkZF05zDy2X2gg" +
                    "3a8VXsAq9dayxBih0lic\",\"maxAccessCount\":null,\"accessCount\":0,\"password\":null,\"emails\":\"" +
                    "recipient@keyguard.test,second@keyguard.test\",\"disabled\":false,\"revisionDate\":\"2026-11-13T" +
                    "15:31:33.3581461Z\",\"expirationDate\":\"2026-11-20T15:31:33.349Z\",\"deletionDate\":\"2026-11-2" +
                    "0T15:31:33.349Z\",\"hideEmail\":false}",
            ),
        ),
    )
}
