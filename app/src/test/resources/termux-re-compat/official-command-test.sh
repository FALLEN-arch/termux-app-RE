set -eu
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
p="$root/app/files/usr"
mkdir -p "$p/libexec/termux-re-compat" "$p/var/lib/apt/lists"
printf '#!/bin/bash\n' > "$p/libexec/termux-re-compat/dpkg"
chmod +x "$p/libexec/termux-re-compat/dpkg"
printf 'key' > "$p/libexec/termux-re-compat/official.gpg"
# Relocate the prefix and the app data directory, so nothing outside the fixture can change.
sed -e "s|^P=.*|P=$p|" -e 's|export PATH=.*|export PATH=/usr/bin:/bin|' \
    -e "s|/data/data/com\\.termux\\.re/f|$root/app/f|g" "$1" > "$root/command"
if sed 1d "$root/command" | grep -q '/data/data'; then echo 'command not relocated' >&2; exit 1; fi
official() { bash "$root/command" "$@"; }
[[ $(official status) == off ]]
official on
[[ $(official status) == on ]]
[[ $(readlink "$root/app/f") == files ]]
# apt must hand the wrapper each archive instead of a directory of links (--recursive).
conf="$p/etc/apt/apt.conf.d/90termux-re-compat"
grep -Fx "Dir::Bin::dpkg \"$p/libexec/termux-re-compat/dpkg\";" "$conf"
grep -Fx 'Dpkg::Install::Recursive "false";' "$conf"
grep -Fx 'Dpkg::Install::Recursive::Force "true";' "$conf"
# Running it again, as the app does after an update, rewrites the same files.
official on
[[ $(official status) == on ]]
touch "$p/var/lib/apt/lists/packages.termux.dev_apt_termux-main_dists_stable_InRelease"
official off
[[ $(official status) == off ]]
[[ ! -e "$conf" && -z $(ls -A "$p/var/lib/apt/lists") ]]
[[ $(readlink "$root/app/f") == files ]]
# A path the owner made is never replaced.
rm "$root/app/f"
mkdir "$root/app/f"
if official on; then echo 'conflicting f path was accepted' >&2; exit 1; fi
[[ -d "$root/app/f" && ! -L "$root/app/f" ]]
echo 'official command fixtures PASS'
