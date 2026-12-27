#!/bin/bash
# Invoked only after the user explicitly accepts the Android SDK license in the app.
set -eu
# Android dependencies are an explicit optional installation, never part of the shell/Python base.
export DEBIAN_FRONTEND=noninteractive
apt-get -o APT::Sandbox::User=root update
apt-get -o APT::Sandbox::User=root -o Dpkg::Use-Pty=0 -y --no-install-recommends install openjdk-17-jdk-headless openjdk-21-jdk-headless qemu-user-static libc6-amd64-cross libgcc-s1-amd64-cross
mkdir -p /opt/andcode/bin /andcode/gradle
cat > /opt/andcode/bin/aapt2 <<'EOF'
#!/bin/sh
exec /usr/bin/qemu-x86_64-static -L /usr/x86_64-linux-gnu /opt/android-sdk/build-tools/36.1.0/aapt2 "$@"
EOF
chmod 755 /opt/andcode/bin/aapt2
cat > /andcode/gradle/gradle.properties <<'EOF'
android.aapt2FromMavenOverride=/opt/andcode/bin/aapt2
org.gradle.workers.max=1
org.gradle.daemon=false
org.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8
EOF
apt-get clean
SDK=/opt/android-sdk
mkdir -p "$SDK/cmdline-tools" /andcode/downloads /andcode/selftest
ARCHIVE=/andcode/downloads/commandlinetools-linux-11076708_latest.zip
trap 'rm -f -- "$ARCHIVE.part"' EXIT
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
 if [ ! -f "$ARCHIVE" ]; then
  curl --fail --location --proto '=https' --proto-redir '=https' --connect-timeout 20 --max-time 1200 --retry 2 --max-filesize 180000000 -o "$ARCHIVE.part" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  mv "$ARCHIVE.part" "$ARCHIVE"
 fi
 if ! printf '2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258  %s\n' "$ARCHIVE" | sha256sum -c -; then
  rm -f -- "$ARCHIVE"
  exit 1
 fi
 rm -rf "$SDK/cmdline-tools/unpack"
 mkdir -p "$SDK/cmdline-tools/unpack"
 unzip -q "$ARCHIVE" -d "$SDK/cmdline-tools/unpack"
 mv "$SDK/cmdline-tools/unpack/cmdline-tools" "$SDK/cmdline-tools/latest"
 rmdir "$SDK/cmdline-tools/unpack"
fi
rm -f -- "$ARCHIVE"
# SDK Manager 12 predates JDK 21: use the bundled OpenJDK 17 for this Java CLI.
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export PATH="$SDK/cmdline-tools/latest/bin:$JAVA_HOME/bin:$PATH"
yes | sdkmanager --sdk_root="$SDK" --licenses >/andcode/sdk-licenses.log 2>&1
sdkmanager --sdk_root="$SDK" 'platforms;android-35' 'build-tools;36.1.0'
# Other API levels can subsequently be installed with sdkmanager in an approved command.
ln -sf "$SDK/cmdline-tools/latest/bin/sdkmanager" /opt/andcode/bin/sdkmanager
/bin/bash /andcode/android-check.sh
