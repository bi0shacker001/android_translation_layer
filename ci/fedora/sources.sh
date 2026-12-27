# SPDX-License-Identifier: GPL-3.0-only
# Shared by the Fedora build and smoke scripts. Use full commit IDs and SHA-256 hashes.
wolfssl_commit=decea12e223869c8f8f3ab5a53dc90b69f436eb2
bionic_commit=6253dec7f24a57a94039a088cb436d880e92e3be
art_commit=381138f574985b593eaaa64ad5660cfc4040d4b4
fixture_commit=061e32a3172c8167b1746768d098f0e62d8f564b
fixture_sha256=bf6726c3e56005a94d076810245519b63059bbdac09c93bf2f465669a3ad1423

fetch_checked() {
    local url=$1 sha256=$2 destination=$3
    curl --fail --silent --show-error --location --retry 3 -o "$destination" "$url"
    printf '%s  %s\n' "$sha256" "$destination" | sha256sum --check
}

checkout_pinned() {
    local url=$1 commit=$2 directory=$3
    git init -q "$directory"
    git -C "$directory" fetch --no-tags --depth=1 "$url" "$commit"
    git -C "$directory" checkout --detach "$commit"
    test "$(git -C "$directory" rev-parse HEAD)" = "$commit"
}
