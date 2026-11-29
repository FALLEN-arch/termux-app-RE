set -eu
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
mkdir -p "$root/p/bin" "$root/p/tmp" "$root/pkg/DEBIAN" "$root/pkg/data/data/com.termux/files/usr/etc" "$root/pkg/data/data/com.termux/files/usr/bin"
cat > "$root/pkg/DEBIAN/control" <<'CONTROL'
Package: compat-fixture
Version: 1
Architecture: all
Maintainer: Test <test@example.com>
Description: compatibility fixture
CONTROL
printf '/data/data/com.termux/files/usr/etc/test\n' > "$root/pkg/DEBIAN/conffiles"
cat > "$root/pkg/DEBIAN/triggers" <<'TRIGGERS'
interest-noawait /data/data/com.termux/files/usr/share/glib-2.0/schemas
activate-noawait ldconfig
interest /data/data/com.termux/files
# see /data/data/com.termux/files/usr/doc
TRIGGERS
printf 'ABC\0/data/data/com.termux/files\0\377XYZ' > "$root/pkg/data/data/com.termux/files/usr/bin/binary"
printf '#!/data/data/com.termux/files/usr/bin/bash\n' > "$root/pkg/data/data/com.termux/files/usr/etc/test"
ln -s /data/data/com.termux/files/usr/etc/test "$root/pkg/data/data/com.termux/files/usr/bin/link"
printf 'unused\n' > "$root/pkg/DEBIAN/md5sums"
dpkg-deb -b "$root/pkg" "$root/input.deb"
sha256sum "$root/input.deb" > "$root/before"
ln -s "$(command -v dpkg-deb)" "$root/p/bin/dpkg-deb"
# The fake dpkg records its arguments and extracts each archive it is given to output0, output1, ...
cat > "$root/p/bin/dpkg" <<'DPKG'
#!/bin/bash
set -eu
printf '%s\n' "$@" > "$TEST_ROOT/args"
grep -qxE -- '--unpack|--install' "$TEST_ROOT/args"
# Extracted trees are removed once rebuilt; only the rebuilt archives remain.
[[ -z $(find "$TEST_ROOT/p/tmp" -mindepth 2 -type d) ]]
n=0
for arg in "$@"; do
    [[ "$arg" == *.deb ]] || continue
    dpkg-deb -R "$arg" "$TEST_ROOT/output$n"
    n=$((n + 1))
done
DPKG
chmod +x "$root/p/bin/dpkg"
# Relocate just the wrapper's tool prefix, so no host installation is possible.
sed -e "s|^P=.*|P=$root/p|" -e 's|export PATH=.*|export PATH=/usr/bin:/bin|' "$1" > "$root/wrapper"
wrapper() { rm -rf "$root/args" "$root"/output*; TEST_ROOT="$root" bash "$root/wrapper" "$@"; }
# Checks that output$1 holds the rewritten fixture.
rewritten() {
    local out="$root/output$1" base="$root/output$1/data/data/com.termux.re/files/usr"
    printf 'ABC\0/data/data/com.termux.re//f\0\377XYZ' > "$root/expected"
    cmp "$root/expected" "$base/bin/binary"
    grep -Fx '/data/data/com.termux.re/files/usr/etc/test' "$out/DEBIAN/conffiles"
    [[ $(readlink "$base/bin/link") == /data/data/com.termux.re//f/usr/etc/test ]]
    (cd "$out"; md5sum -c DEBIAN/md5sums)
    # File trigger paths name the real prefix; other trigger names and comments are not paths.
    printf '%s\n' 'interest-noawait /data/data/com.termux.re/files/usr/share/glib-2.0/schemas' \
        'activate-noawait ldconfig' 'interest /data/data/com.termux.re/files' \
        '# see /data/data/com.termux.re//f/usr/doc' > "$root/expected"
    cmp "$root/expected" "$out/DEBIAN/triggers"
}
wrapper --unpack "$root/input.deb"
sha256sum -c "$root/before"
rewritten 0
[[ -z $(ls -A "$root/p/tmp") ]]
# A failing dpkg must propagate its status and still clean temporary copies.
cp "$root/p/bin/dpkg" "$root/fake-dpkg"
printf '#!/bin/bash\nexit 42\n' > "$root/p/bin/dpkg"
set +e
wrapper --unpack "$root/input.deb"
result=$?
set -e
[[ $result == 42 ]]
[[ -z $(ls -A "$root/p/tmp") ]]
cp "$root/fake-dpkg" "$root/p/bin/dpkg"
# Protected app integrations must fail before real dpkg is called.
sed -i 's/Package: compat-fixture/Package: termux-tools/' "$root/pkg/DEBIAN/control"
dpkg-deb -b "$root/pkg" "$root/protected.deb"
if wrapper --unpack "$root/protected.deb"; then
    echo 'protected package was accepted' >&2; exit 1
fi
[[ ! -e "$root/args" ]]
# Our archive is handed through byte-for-byte, with the original pathname.
rm -rf "$root/pkg/data/data/com.termux"
mkdir -p "$root/pkg/data/data/com.termux.re/files/usr"
echo own > "$root/pkg/data/data/com.termux.re/files/usr/own"
rm "$root/pkg/DEBIAN/conffiles" "$root/pkg/DEBIAN/md5sums" "$root/pkg/DEBIAN/triggers"
dpkg-deb -b "$root/pkg" "$root/own.deb"
wrapper --unpack "$root/own.deb"
test -f "$root/output0/data/data/com.termux.re/files/usr/own"
grep -Fx "$root/own.deb" "$root/args"
# apt's recursive install: a directory of numbered links to the archives. Each archive goes through
# the rewrite, in order, and dpkg gets the archives instead of the directory. A directory named like
# the --status-fd value stays a value.
links="$root/apt-dpkg-install-test"
mkdir "$links" "$root/3"
ln -s "$root/input.deb" "$links/0-compat-fixture_1_all.deb"
ln -s "$root/own.deb" "$links/1-termux-tools_1_all.deb"
(cd "$root"; wrapper --status-fd 3 --unpack --auto-deconfigure --recursive "$links")
rewritten 0
test -f "$root/output1/data/data/com.termux.re/files/usr/own"
mapfile -t passed < "$root/args"
[[ ${#passed[@]} == 6 && ${passed[0]} == --status-fd && ${passed[1]} == 3 && ${passed[2]} == --unpack ]]
[[ ${passed[3]} == --auto-deconfigure && ${passed[4]} == "$root"/p/tmp/termux-re-compat.*.deb ]]
[[ ${passed[5]} == "$links/1-termux-tools_1_all.deb" ]]
[[ -z $(ls -A "$root/p/tmp") ]]
# The short option and nested directories work the same way.
mkdir "$links/nested"
mv "$links/1-termux-tools_1_all.deb" "$links/nested/"
wrapper -R --install "$links"
grep -Fx "$links/nested/1-termux-tools_1_all.deb" "$root/args"
if grep -qxF -e -R -e "$links" "$root/args"; then echo 'dpkg was given the directory' >&2; exit 1; fi
# The protected-package refusal also covers archives found in the directory.
ln -s "$root/protected.deb" "$links/2-termux-tools_1_all.deb"
if wrapper --unpack --recursive "$links"; then
    echo 'protected package was accepted from a recursive install' >&2; exit 1
fi
[[ ! -e "$root/args" ]]
[[ -z $(ls -A "$root/p/tmp") ]]
echo 'wrapper fixtures PASS'
