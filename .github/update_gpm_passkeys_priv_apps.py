import json
import requests

URL_APPS = "https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json"

EXTRA_APPS = [
    {
        "type": "android",
        "info": {
            "package_name": "org.chromium.chrome",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "A8:56:48:50:79:BC:B3:57:BF:BE:69:BA:19:A9:BA:43:CD:0A:D9:AB:22:67:52:C7:80:B6:88:8A:FD:48:21:6B"
                }
            ]
        }
    },
    {
        "type": "android",
        "info": {
            "package_name": "org.cromite.cromite",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "63:3F:A4:1D:82:11:D6:D0:91:6A:81:9B:89:66:8C:6D:E9:2E:64:23:2D:A6:7F:9D:16:FD:81:C3:B7:E9:23:FF"
                }
            ]
        }
    },
    # Firefox Nightly for Developers
    # https://play.google.com/store/apps/details?id=org.mozilla.fenix
    {
      "type": "android",
      "info": {
        "package_name": "org.mozilla.fenix",
        "signatures": [
          {
            "build": "release",
            "cert_fingerprint_sha256": "50:04:77:90:88:E7:F9:88:D5:BC:5C:C5:F8:79:8F:EB:F4:F8:CD:08:4A:1B:2A:46:EF:D4:C8:EE:4A:EA:F2:11"
          }
        ]
      }
    },
    # IronFox
    # https://gitlab.com/ironfox-oss/IronFox
    {
        "type": "android",
        "info": {
            "package_name": "org.ironfoxoss.ironfox",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "C5:E2:91:B5:A5:71:F9:C8:CD:9A:97:99:C2:C9:4E:02:EC:97:03:94:88:93:F2:CA:75:6D:67:B9:42:04:F9:04"
                }
            ]
        }
    },
    # IronFox Nightly
    # https://gitlab.com/ironfox-oss/IronFox
    {
        "type": "android",
        "info": {
            "package_name": "org.ironfoxoss.ironfox.nightly",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "C5:E2:91:B5:A5:71:F9:C8:CD:9A:97:99:C2:C9:4E:02:EC:97:03:94:88:93:F2:CA:75:6D:67:B9:42:04:F9:04"
                }
            ]
        }
    },
    # Fennec F-Droid
    # https://f-droid.org/en/packages/org.mozilla.fennec_fdroid/
    {
        "type": "android",
        "info": {
            "package_name": "org.mozilla.fennec_fdroid",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "06:66:53:58:EF:D8:BA:05:BE:23:6A:47:A1:2C:B0:95:8D:7D:75:DD:93:9D:77:C2:B3:1F:53:98:53:7E:BD:C5"
                }
            ]
        }
    },
    # Mull F-Droid
    # https://f-droid.org/uk/packages/us.spotco.fennec_dos/
    {
        "type": "android",
        "info": {
            "package_name": "us.spotco.fennec_dos",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "26:0E:0A:49:67:8C:78:B7:0C:02:D6:53:7A:DD:3B:6D:C0:A1:71:71:BB:DE:8C:E7:5F:D4:02:6A:8A:3E:18:D2"
                },
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "FF:81:F5:BE:56:39:65:94:EE:E7:0F:EF:28:32:25:6E:15:21:41:22:E2:BA:9C:ED:D2:60:05:FF:D4:BC:AA:A8"
                }
            ]
        }
    },
    # Iceraven
    # https://github.com/fork-maintainers/iceraven-browser
    {
        "type": "android",
        "info": {
            "package_name": "io.github.forkmaintainers.iceraven",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "9C:0D:22:37:9F:48:7B:70:A4:F9:F8:BE:C0:17:3C:F9:1A:16:44:F0:8F:93:38:5B:5B:78:2C:E3:76:60:BA:81"
                }
            ]
        }
    },
    # Titanium browser
    # https://github.com/jqssun/android-titanium-browser
    {
        "type": "android",
        "info": {
            "package_name": "io.github.jqssun.helium",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "09:55:40:49:4D:53:F4:8C:A0:51:BC:86:C3:92:C4:6E:DB:29:72:5D:A5:59:2B:D8:AF:3C:3D:02:7B:31:66:BB"
                }
            ]
        }
    },
    # Via (Chinese version)
    # https://github.com/tuyafeng/Via
    # Certificate verified from https://res.viayoo.com/v1/via-release-cn.apk (7.3.3)
    {
        "type": "android",
        "info": {
            "package_name": "mark.via",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "3D:F7:F8:9D:3B:8D:13:15:F0:57:10:C9:14:FC:CB:CF:3A:4E:24:98:0A:FD:DC:CB:8D:CE:BD:E9:08:36:A3:90"
                }
            ]
        }
    },
    # Via (Global version)
    # https://github.com/tuyafeng/Via
    # Certificate verified from https://res.viayoo.com/v1/via-release.apk (7.3.3)
    {
        "type": "android",
        "info": {
            "package_name": "mark.via.gp",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "3D:F7:F8:9D:3B:8D:13:15:F0:57:10:C9:14:FC:CB:CF:3A:4E:24:98:0A:FD:DC:CB:8D:CE:BD:E9:08:36:A3:90"
                }
            ]
        }
    },
    # Ecosia
    # https://play.google.com/store/apps/details?id=com.ecosia.android
    {
        "type": "android",
        "info": {
            "package_name": "com.ecosia.android",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "F5:22:D5:DF:0A:B5:92:16:8B:DE:E6:15:14:13:FD:98:02:27:22:F7:F2:F8:5E:FE:72:B8:1E:28:DD:EC:76:5C"
                }
            ]
        }
    },
    # WebLibre
    # https://github.com/FaFre/WebLibre
    # Certificates published at https://github.com/FaFre/WebLibre#readme
    # (GitHub Releases / Google Play, then F-Droid)
    {
        "type": "android",
        "info": {
            "package_name": "eu.weblibre.gecko",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "8F:52:6E:1E:53:D6:BD:4D:FB:F4:F4:B9:3C:2A:91:EC:B5:CB:8D:A5:E1:4A:D9:4C:25:70:E1:E3:C7:13:52:7F"
                },
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "BB:2A:97:F5:61:53:35:C9:E5:7C:86:6F:1C:30:ED:4F:D7:D7:BD:DC:BC:BC:06:68:FE:93:A5:79:17:3D:3D:2D"
                }
            ]
        }
    },
    # WebLibre Alpha (GitHub Releases only)
    # https://github.com/FaFre/WebLibre
    {
        "type": "android",
        "info": {
            "package_name": "eu.weblibre.gecko.alpha",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "8F:52:6E:1E:53:D6:BD:4D:FB:F4:F4:B9:3C:2A:91:EC:B5:CB:8D:A5:E1:4A:D9:4C:25:70:E1:E3:C7:13:52:7F"
                }
            ]
        }
    },
    # LibreCaBLE
    # Certificate verified from https://github.com/GN998/LibreCaBLE/releases/tag/v1.8.9
    {
        "type": "android",
        "info": {
            "package_name": "io.github.gn998.librecable",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "86:44:E2:17:76:07:C7:5C:BC:B7:E3:DE:0E:AB:3E:BB:E6:3B:0B:59:56:BC:1C:A0:DB:EC:53:3E:49:31:1F:E1"
                }
            ]
        }
    },
    # Aerium
    # https://github.com/aerium-browser/aerium-browser-core
    # Certificate verified from https://github.com/aerium-browser/aerium-browser-core/releases/tag/v160.0.8195.15
    # The app rotated its key: this is the original certificate, the one Android matches on every
    # version. The README lists it as the one for Android 12 and older.
    {
        "type": "android",
        "info": {
            "package_name": "com.aeriumbrowser.android",
            "signatures": [
                {
                    "build": "release",
                    "cert_fingerprint_sha256": "BD:ED:28:12:DF:1D:31:54:C0:1A:E7:13:89:D4:52:D9:21:00:02:00:D4:66:C1:90:4D:9A:DF:A8:45:68:5D:D4"
                }
            ]
        }
    },
]

response = requests.get(
    URL_APPS,
)

json_obj = response.json()
# Add extra apps to the resulting privileged
# apps list.
for extra in EXTRA_APPS:
    apps = json_obj["apps"]
    for app in apps:
        if app["type"] == extra["type"] and app["info"]["package_name"] == extra["info"]["package_name"]:
            break
    else:
        apps.append(extra)
json_text = json.dumps(json_obj, indent=2)

with open('common/src/commonMain/composeResources/files/gpm_passkeys_privileged_apps.json', 'w') as f:
    f.write(json_text)
