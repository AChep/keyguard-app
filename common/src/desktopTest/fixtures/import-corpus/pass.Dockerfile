# Test-only environment of the pass stores of the import corpus: gopass and
# pass-import, run by generate_pass.py. See
# common/src/desktopTest/resources/import-corpus/README.md.
FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ca-certificates \
        curl \
        git \
        gnupg \
        pass \
        python3 \
        python3-venv \
    && rm -rf /var/lib/apt/lists/*

# gopass from its GitHub release, checked against the digests GitHub lists
# for the release assets.
ARG TARGETARCH
ARG GOPASS_VERSION=1.17.7
ARG GOPASS_SHA256_AMD64=c232052b99e6615a666912bea770164541c1a6de7c0e3e1b3b765ab8809d7fb4
ARG GOPASS_SHA256_ARM64=3e914a0eec41572dc770fabf326ffe14ef585e95a1f2494407c718948d1e3d2f
RUN case "$TARGETARCH" in \
        amd64) sha256="$GOPASS_SHA256_AMD64" ;; \
        arm64) sha256="$GOPASS_SHA256_ARM64" ;; \
        *) echo "Unsupported architecture $TARGETARCH" >&2; exit 1 ;; \
    esac \
    && deb="/tmp/gopass_${GOPASS_VERSION}_linux_${TARGETARCH}.deb" \
    && curl -fsSL -o "$deb" \
        "https://github.com/gopasspw/gopass/releases/download/v${GOPASS_VERSION}/gopass_${GOPASS_VERSION}_linux_${TARGETARCH}.deb" \
    && echo "$sha256  $deb" | sha256sum -c - \
    && dpkg -i "$deb" \
    && rm "$deb"

ARG PASS_IMPORT_VERSION=3.5
RUN python3 -m venv /opt/pass-import \
    && /opt/pass-import/bin/pip install --no-cache-dir "pass-import==${PASS_IMPORT_VERSION}"
ENV PATH="/opt/pass-import/bin:${PATH}"
