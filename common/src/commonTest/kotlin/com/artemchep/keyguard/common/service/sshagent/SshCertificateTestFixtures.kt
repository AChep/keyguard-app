package com.artemchep.keyguard.common.service.sshagent

// The published test key and certificates of the vendored ssh-key crate:
// thirdParty/rust/ssh-key-0.6.7-keyguard/tests/examples/.

/** `id_ed25519`, the key that every certificate below certifies. */
internal const val TEST_ED25519_PRIVATE_KEY =
    "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwA" +
    "AAAtzc2gtZW\nQyNTUxOQAAACCzPq7zfqLffKoBDe/eo04kH2XxtSmk9D7RQyf1xUqrYgAAAJgAIAxdACAM\nXQAAAAtzc2g" +
    "tZWQyNTUxOQAAACCzPq7zfqLffKoBDe/eo04kH2XxtSmk9D7RQyf1xUqrYg\nAAAEC2BsIi0QwW2uFscKTUUXNHLsYX4Fxla" +
    "SDSblbAj7WR7bM+rvN+ot98qgEN796jTiQf\nZfG1KaT0PtFDJ/XFSqtiAAAAEHVzZXJAZXhhbXBsZS5jb20BAgMEBQ==\n-" +
    "----END OPENSSH PRIVATE KEY-----\n"

/** `id_ed25519.pub`. */
internal const val TEST_ED25519_PUBLIC_KEY =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAILM+rvN+ot98qgEN796jTiQfZfG1KaT0PtFDJ/XFSqti user@example.co" +
    "m"

internal const val TEST_ED25519_FINGERPRINT = "SHA256:UCUiLr7Pjs9wFFJMDByLgc3NrtdU344OgUM45wZPcIQ"

/** `ed25519-user-forever-cert.pub`: a user certificate that never expires. */
internal const val TEST_ED25519_USER_CERTIFICATE =
    "ssh-ed25519-cert-v01@openssh.com AAAAIHNzaC1lZDI1NTE5LWNlcnQtdjAxQG9wZW5zc2guY29tAAAAIPOmlVBAtxv" +
    "SFYDdF0F9PH+bk1thCIzQJ/ZvnZEh8jXOAAAAILM+rvN+ot98qgEN796jTiQfZfG1KaT0PtFDJ/XFSqtiAAAAAAAAAAAAAAA" +
    "BAAAAHWtleWd1YXJkLWVkMjU1MTktdXNlci1mb3JldmVyAAAADQAAAAl0ZXN0LXVzZXIAAAAAAAAAAP//////////AAAAAAA" +
    "AAIIAAAAVcGVybWl0LVgxMS1mb3J3YXJkaW5nAAAAAAAAABdwZXJtaXQtYWdlbnQtZm9yd2FyZGluZwAAAAAAAAAWcGVybWl" +
    "0LXBvcnQtZm9yd2FyZGluZwAAAAAAAAAKcGVybWl0LXB0eQAAAAAAAAAOcGVybWl0LXVzZXItcmMAAAAAAAAAAAAAADMAAAA" +
    "Lc3NoLWVkMjU1MTkAAAAgyUI7e+fYO3X2o0IqysZWRq2W3MXBibcnLGXK0gPfN6EAAABTAAAAC3NzaC1lZDI1NTE5AAAAQKL" +
    "SdyH9xzhS4RQ1Q4fHQQHmEQMlotDcSQZRSqaJ6HMZnBB9wto14acydCKZms9/HDRTZ3kUp/6e36idXYKGqQY= user@examp" +
    "le.com"

/**
 * `id_ed25519-cert-with-p256-ca.pub`: a user certificate valid from
 * 2022-04-09T14:35:39Z to 2100-03-05T14:35:39Z.
 */
internal const val TEST_ED25519_BOUNDED_USER_CERTIFICATE =
    "ssh-ed25519-cert-v01@openssh.com AAAAIHNzaC1lZDI1NTE5LWNlcnQtdjAxQG9wZW5zc2guY29tAAAAIE7x9ln6uZL" +
    "LkfXM8iatrnAAuytVHeCznU8VlEgx7TvLAAAAILM+rvN+ot98qgEN796jTiQfZfG1KaT0PtFDJ/XFSqtiAAAAAAAAAAAAAAA" +
    "BAAAAFGVkMjU1MTktd2l0aC1wMjU2LWNhAAAAAAAAAABiUZm7AAAAAPTaMrsAAAAAAAAAggAAABVwZXJtaXQtWDExLWZvcnd" +
    "hcmRpbmcAAAAAAAAAF3Blcm1pdC1hZ2VudC1mb3J3YXJkaW5nAAAAAAAAABZwZXJtaXQtcG9ydC1mb3J3YXJkaW5nAAAAAAA" +
    "AAApwZXJtaXQtcHR5AAAAAAAAAA5wZXJtaXQtdXNlci1yYwAAAAAAAAAAAAAAaAAAABNlY2RzYS1zaGEyLW5pc3RwMjU2AAA" +
    "ACG5pc3RwMjU2AAAAQQR8H9hzDOU0V76NkkCY7DZIgw+SqoojY6xlb91FIfpjE+UR8YkbTp5ar44ULQatFaZqQlfz8FHYToo" +
    "OL5G6gHBHAAAAZAAAABNlY2RzYS1zaGEyLW5pc3RwMjU2AAAASQAAACEA/0Cwxhkac5AeNYE958j8GgvmkIESDH1TE7QYIqx" +
    "sFsIAAAAgTEw8WVjlz8AnvyaKGOUELMpyFFJagtD2JFAIAJvilrc= user@example.com"

internal const val TEST_ED25519_BOUNDED_USER_CERTIFICATE_VALID_AFTER = 1_649_514_939L

internal const val TEST_ED25519_BOUNDED_USER_CERTIFICATE_VALID_BEFORE = 4_107_940_539L

/** `id_ed25519-cert.pub`: a host certificate. */
internal const val TEST_ED25519_HOST_CERTIFICATE =
    "ssh-ed25519-cert-v01@openssh.com AAAAIHNzaC1lZDI1NTE5LWNlcnQtdjAxQG9wZW5zc2guY29tAAAAIAYkJPGaYen" +
    "7NK8MwZwWmNAyRaFNsc86AU9NObU2cM2uAAAAILM+rvN+ot98qgEN796jTiQfZfG1KaT0PtFDJ/XFSqtiAAAAAAAAAAAAAAA" +
    "CAAAAB2VkMjU1MTkAAAAUAAAAEGhvc3QuZXhhbXBsZS5jb20AAAAAYkx3NwAAAAB8DuY3AAAAAAAAAAAAAAAAAAAAMwAAAAt" +
    "zc2gtZWQyNTUxOQAAACCzPq7zfqLffKoBDe/eo04kH2XxtSmk9D7RQyf1xUqrYgAAAFMAAAALc3NoLWVkMjU1MTkAAABApVX" +
    "BNiYPlPoa1BYH5G4NP9XtjTMZlm7HO5GdbLSvvAw5Vdob7Ka+23hB7isJKHYtzFGGSKXAqxp/Zi8REbCaAw== user@examp" +
    "le.com"

internal const val TEST_ED25519_HOST_CERTIFICATE_VALID_AFTER = 1_649_178_423L

internal const val TEST_ED25519_HOST_CERTIFICATE_VALID_BEFORE = 2_081_351_223L

/**
 * The start of `id_mldsa44_ed25519-cert.pub`. OpenSSH names this certificate
 * type without the `-cert-v01@openssh.com` suffix. The blob is cut short:
 * only the type and the base64 body matter to the tests that use it.
 */
internal const val TEST_MLDSA44_ED25519_CERTIFICATE_HEAD =
    "ssh-mldsa44-ed25519-cert AAAAGHNzaC1tbGRzYTQ0LWVkMjU1MTktY2VydAAAACCSUKIgdPeR2ErC/As5/37UwVgIIJT" +
    "3O3xYROqoitziLAAABUDQLfG9 keyguard-mldsa44-ed25519"

/** `id_mldsa44_ed25519.pub` of the SSH import corpus in desktopTest resources. */
internal const val TEST_MLDSA44_ED25519_PUBLIC_KEY =
    "ssh-mldsa44-ed25519 AAAAE3NzaC1tbGRzYTQ0LWVkMjU1MTkAAAVA0C3xveREGeDebgypDwPKygG3QHFLaYfxDT+kTrlh" +
    "mimII0CZ+oAP2Fs3lABbET1CR7vpmjuWFaw8LLmSgiiLo/8BGZew/YalW5kiPXtYgCvSM+wkuxs27KozqBKPW+J8jUS0bMzd" +
    "7nC8JV8TXBWRya3eFa2OLelwhi/8wit8hJ16J3qb0GG8kLP6MZAgDWSnClJwUDs6cyZ+PHdnrTwatD1uLzn8L+PzHRdjNjhC" +
    "QMn29h613OS1ZCo2YEseBw8CpvWOLCWggnHZxDqPDfXrnJfqoEjQpzmIvHlSeKlVfi+Uvu+QuI6rKUWinqERGbYmpb9TzOXU" +
    "twgfme8ixCnqGUpljUqJ5+6Q8vdrY9NVHIh5urMq4/o/CejXvjbqWENOxhDKZtbZqGWE2ErGx6geMrEzBl84J61vcbMPpaLd" +
    "EjfQiBSeH+ACosROqQroSIg6O5GkSqZKTYTk1aWRqmLHtC3rKC+iC4nZ5+Kk7nQxhfI1kD8R9AkIztMcZawKvvKAeKy908PE" +
    "kMfl0aV2T/LamQyxMWJlX+rbK1c/CIccJK8qCAGIH//wI8z8RiVb5YKE1Ei+HqrOk48A5iJdHH+72cWDko6/rKojPop+EDR4" +
    "BNNOYwFm2qt7nTKuK0uudOqIRKEGNQEFxBgzIIjX+eII/QJGr0nt3AA+nbS6CTarj0P1LTkWX1kfrZqaNpp46kK2pBNXov99" +
    "tS1YOa8sXcv+ZTjvIix6NAHnuCfDYzcI9u7EOTj5/6iEE0mQFDYHJMFXJhhUDBm+G6MT1O3tH+1+D2MwKkSj6twllZnehZbE" +
    "46s6ja/OlD3dg0dMuDr8ndKLSrSJF8RpgJdko42z3C3zqhc321ZPLWyAebOa3H85yZAUlIwZ66WtJvu9tZQbuWyRXZOTbGRe" +
    "fGDHAaUmgPpgwWpyznsbgW+1rQsQt836ghpJz7T9ExaJ1e3WQHoq7RnWTNyhukFHZKJcUu7eGJQeNdG6vwfPXwo8KKOut7+B" +
    "438HQb4RKrhmwLz1TBDJoP2YeFhkhRJejTAn4sJtO9Rm5SdAKSDqNs1fkAyqpwhdKjETI4MiSteR+k3b2GmMCXzgcS2AhkBN" +
    "k6eDAE0CLYi3wuZB4ZCXlcQ/Akt07jOwmvwJLwMucDUDefwFwiKpXN6kQOuHDBylgvkllzDY7a/qdabfe8/AKFje7zJG/a/w" +
    "rmk87D4nVFrkrFV8lBpPwEmlnYso+3emDux0htKQXp6aakm1uQiXXrmQcJBeR2xhvaDKNUtJD5cSlTpnbvPc/pR6La9Vv7U2" +
    "Wg2fI8KouJztXOXiFUcRxGFoR+av5tNtQ6fxKPHDQKa699LClgHuqz9ld2RNi64rRqnLmKm7oNS+HwshH/8tJ9LTH7vOtrGE" +
    "CM+qGNza8YAjd4QKSPJ0bocuJ2zgnW+ZZPqhbrHvsGgnXd+yHlldop0BEMXlPUK/dD0dcRofHWtKDxesrzQodHTn4ji2vApg" +
    "KiD7IgeGLArXaXaOmCz8FyZ90133czgm/kHwVWFonUKhOFNXdMhd7rFFWoxabXkQk3gpEdpwChGnbExmPmoxbJoyUsi0Tgpl" +
    "J5Sie4e6FRzt4wqY/7PAAyhsvccngA+Ul/DfhtbPZ9hxX7pB4nRjo0fd9LhresBVYGwKVvXrV3CB+qCSy0xLPlkXr3Rxxbv2" +
    "i8GWmWeBQFfk53Z2wNWB9JPBC/Vqt6459nlU7IqeILHqZ/p9pXAPFU8QY36+ntTQ1lKXI/DibkXcdE2XvGCpDzv4SOsy78b4" +
    "6kxebV2jvHYNhIk8lSbudY8Q keyguard-mldsa44-ed25519"

internal const val TEST_MLDSA44_ED25519_FINGERPRINT = "SHA256:jQ0CfGMIfRZ2mMB+7+CZEfZZnopZsiB6MrXQk1quaF4"
